package dev.paulinotech.atlas.tpu;

import android.content.Context;
import android.util.Log;
import androidx.annotation.NonNull;
import com.google.ai.edge.litert.Accelerator;
import com.google.ai.edge.litert.BuiltinNpuAcceleratorProvider;
import com.google.ai.edge.litert.CompiledModel;
import com.google.ai.edge.litert.Environment;
import com.google.ai.edge.litert.NpuCompatibilityChecker;
import com.google.ai.edge.litert.TensorBuffer;
import java.io.File;
import java.util.Collections;
import java.util.Map;

/**
 * Reusable LiteRT 2.3.2 backend supporting both Google Tensor G5 (buenos_b0) AOT NPU
 * and explicit ARMv9 CPU XNNPACK execution (for fallback or head-to-head NPU vs CPU duels).
 * Calling close() releases the LiteRT session so SSWRP_TPU powers down to 0.00 mW idle.
 */
public final class LiteRtGenericTpuBackend {
    private static final String TAG = "AtlasGenericTpu";
    private static final String SIGNATURE = "serving_default";
    private static final String INPUT_NAME = "x";
    private static final String OUTPUT_NAME = "y";

    private Environment env;
    private CompiledModel model;
    private TensorBuffer inputBuffer;
    private TensorBuffer outputBuffer;
    private Map<String, TensorBuffer> inputMap;
    private Map<String, TensorBuffer> outputMap;
    private volatile TpuBackendKind kind = TpuBackendKind.UNLOADED;

    @NonNull
    public TpuBackendKind getKind() {
        return kind;
    }

    /** Opens on Tensor G5 NPU first, automatically falling back to CPU XNNPACK if unavailable. */
    public boolean open(@NonNull Context context, @NonNull String g5Path, @NonNull String cpuPath) {
        if (openNpuOnly(context, g5Path)) return true;
        return openCpuOnly(context, cpuPath);
    }

    public boolean openNpuOnly(@NonNull Context context, @NonNull String g5Path) {
        close();
        try {
            BuiltinNpuAcceleratorProvider provider = new BuiltinNpuAcceleratorProvider(
                context, NpuCompatibilityChecker.Companion.getGoogleTensor());
            Environment npuEnv = Environment.create(context, provider);
            if (npuEnv.getAvailableAccelerators().contains(Accelerator.NPU) && new File(g5Path).isFile()) {
                CompiledModel.Options options = new CompiledModel.Options(Accelerator.NPU, Accelerator.NONE);
                CompiledModel compiled = CompiledModel.create(g5Path, options, npuEnv);
                TensorBuffer inBuf = compiled.createInputBuffer(INPUT_NAME, SIGNATURE);
                TensorBuffer outBuf = compiled.createOutputBuffer(OUTPUT_NAME, SIGNATURE);
                env = npuEnv;
                model = compiled;
                inputBuffer = inBuf;
                outputBuffer = outBuf;
                inputMap = Collections.singletonMap(INPUT_NAME, inBuf);
                outputMap = Collections.singletonMap(OUTPUT_NAME, outBuf);
                kind = TpuBackendKind.TENSOR_G5_NPU;
                return true;
            }
            npuEnv.close();
        } catch (Throwable err) {
            Log.w(TAG, "Tensor G5 NPU open failed (" + err.getClass().getSimpleName() + ")");
            close();
        }
        return false;
    }

    public boolean openCpuOnly(@NonNull Context context, @NonNull String cpuPath) {
        close();
        try {
            if (!new File(cpuPath).isFile()) return false;
            Environment cpuEnv = Environment.create(context);
            CompiledModel.Options options = new CompiledModel.Options(Accelerator.CPU);
            CompiledModel compiled = CompiledModel.create(cpuPath, options, cpuEnv);
            TensorBuffer inBuf = compiled.createInputBuffer(INPUT_NAME, SIGNATURE);
            TensorBuffer outBuf = compiled.createOutputBuffer(OUTPUT_NAME, SIGNATURE);
            env = cpuEnv;
            model = compiled;
            inputBuffer = inBuf;
            outputBuffer = outBuf;
            inputMap = Collections.singletonMap(INPUT_NAME, inBuf);
            outputMap = Collections.singletonMap(OUTPUT_NAME, outBuf);
            kind = TpuBackendKind.CPU_XNNPACK;
            return true;
        } catch (Throwable err) {
            Log.w(TAG, "LiteRT CPU XNNPACK open failed (" + err.getClass().getSimpleName() + ")");
            close();
            return false;
        }
    }

    public boolean run(@NonNull float[] input, @NonNull float[] output) {
        if (model == null || inputBuffer == null || outputBuffer == null) return false;
        try {
            inputBuffer.writeFloat(input);
            model.run(inputMap, outputMap, SIGNATURE);
            float[] out = outputBuffer.readFloat();
            if (out == null || out.length < output.length) return false;
            System.arraycopy(out, 0, output, 0, output.length);
            return true;
        } catch (Throwable err) {
            return false;
        }
    }

    public void close() {
        if (inputBuffer != null) { try { inputBuffer.close(); } catch (Throwable ignored) {} inputBuffer = null; }
        if (outputBuffer != null) { try { outputBuffer.close(); } catch (Throwable ignored) {} outputBuffer = null; }
        inputMap = null;
        outputMap = null;
        if (model != null) { try { model.close(); } catch (Throwable ignored) {} model = null; }
        if (env != null) { try { env.close(); } catch (Throwable ignored) {} env = null; }
        kind = TpuBackendKind.UNLOADED;
    }
}
