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
 * Strongly-typed LiteRT 2.3.2 Google Tensor G5 (buenos_b0) NPU backend for the 64-bin Acoustic / Ultrasonic Classifier.
 * Mirrors LiteRtRfBackend: prefers Tensor G5 NPU, falls back cleanly to LiteRT CPU XNNPACK, and releases to 0.00 mW on close().
 */
public final class LiteRtAudioBackend {
    private static final String TAG = "AtlasAudioTpu";
    private static final String SIGNATURE = "serving_default";
    private static final String INPUT_NAME = "x";
    private static final String OUTPUT_NAME = "y";
    public static final int OUTPUT_FLOATS = 8;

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

    public boolean open(@NonNull Context context, @NonNull String g5Path, @NonNull String cpuPath) {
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
                Log.i(TAG, "Opened Tensor G5 TPU Audio/Ultrasonic Classifier (" + g5Path + ")");
                return true;
            }
            npuEnv.close();
        } catch (Throwable err) {
            Log.w(TAG, "Tensor G5 Audio NPU unavailable (" + err.getClass().getSimpleName() + "); trying CPU XNNPACK");
            close();
        }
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
            Log.w(TAG, "LiteRT Audio CPU fallback failed: " + err.getClass().getSimpleName());
            close();
            return false;
        }
    }

    public boolean run(@NonNull float[] input64, @NonNull float[] output8) {
        if (model == null || inputBuffer == null || outputBuffer == null) return false;
        try {
            inputBuffer.writeFloat(input64);
            model.run(inputMap, outputMap, SIGNATURE);
            float[] out = outputBuffer.readFloat();
            if (out == null || out.length < OUTPUT_FLOATS) return false;
            System.arraycopy(out, 0, output8, 0, OUTPUT_FLOATS);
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
