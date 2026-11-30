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
 * Strongly-typed LiteRT 2.3.2 Google Tensor G5 (buenos_b0) NPU backend with automatic CPU XNNPACK fallback.
 * Written in Java so Atlas's Kotlin compiler stays completely decoupled from LiteRT's Kotlin metadata version.
 * Calling close() releases the LiteRT session so SSWRP_TPU powers down to 0.00 mW on both Core and SRAM rails.
 */
public final class LiteRtRfBackend implements RfBrainBackend {
    private static final String TAG = "AtlasRfTpu";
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
    @Override
    public TpuBackendKind getKind() {
        return kind;
    }

    @Override
    public boolean open(@NonNull Context context, @NonNull String g5ModelPath, @NonNull String cpuModelPath) {
        close();
        // 1. Prefer Google Tensor G5 AOT NPU path
        try {
            BuiltinNpuAcceleratorProvider provider = new BuiltinNpuAcceleratorProvider(
                context, NpuCompatibilityChecker.Companion.getGoogleTensor());
            Environment npuEnv = Environment.create(context, provider);
            if (npuEnv.getAvailableAccelerators().contains(Accelerator.NPU) && new File(g5ModelPath).isFile()) {
                CompiledModel.Options options = new CompiledModel.Options(Accelerator.NPU, Accelerator.NONE);
                CompiledModel compiled = CompiledModel.create(g5ModelPath, options, npuEnv);
                TensorBuffer inBuf = compiled.createInputBuffer(INPUT_NAME, SIGNATURE);
                TensorBuffer outBuf = compiled.createOutputBuffer(OUTPUT_NAME, SIGNATURE);
                env = npuEnv;
                model = compiled;
                inputBuffer = inBuf;
                outputBuffer = outBuf;
                inputMap = Collections.singletonMap(INPUT_NAME, inBuf);
                outputMap = Collections.singletonMap(OUTPUT_NAME, outBuf);
                kind = TpuBackendKind.TENSOR_G5_NPU;
                Log.i(TAG, "Opened Tensor G5 TPU RF Brain (" + g5ModelPath + ")");
                return true;
            }
            npuEnv.close();
        } catch (Throwable err) {
            Log.w(TAG, "Tensor G5 NPU unavailable (" + err.getClass().getSimpleName() + ": " + err.getMessage() + "); trying CPU XNNPACK");
            close();
        }

        // 2. Fallback to LiteRT CPU XNNPACK on non-Tensor devices
        try {
            if (!new File(cpuModelPath).isFile()) return false;
            Environment cpuEnv = Environment.create(context);
            CompiledModel.Options options = new CompiledModel.Options(Accelerator.CPU);
            CompiledModel compiled = CompiledModel.create(cpuModelPath, options, cpuEnv);
            TensorBuffer inBuf = compiled.createInputBuffer(INPUT_NAME, SIGNATURE);
            TensorBuffer outBuf = compiled.createOutputBuffer(OUTPUT_NAME, SIGNATURE);
            env = cpuEnv;
            model = compiled;
            inputBuffer = inBuf;
            outputBuffer = outBuf;
            inputMap = Collections.singletonMap(INPUT_NAME, inBuf);
            outputMap = Collections.singletonMap(OUTPUT_NAME, outBuf);
            kind = TpuBackendKind.CPU_XNNPACK;
            Log.i(TAG, "Opened LiteRT CPU XNNPACK RF Brain (" + cpuModelPath + ")");
            return true;
        } catch (Throwable err) {
            Log.w(TAG, "LiteRT CPU fallback failed (" + err.getClass().getSimpleName() + ": " + err.getMessage() + ")");
            close();
            return false;
        }
    }

    @Override
    public boolean run(@NonNull float[] input64, @NonNull float[] output16) {
        if (model == null || inputBuffer == null || outputBuffer == null) return false;
        try {
            inputBuffer.writeFloat(input64);
            model.run(inputMap, outputMap, SIGNATURE);
            float[] out = outputBuffer.readFloat();
            if (out == null || out.length < AtlasRfBrain.OUTPUT_FLOATS) return false;
            System.arraycopy(out, 0, output16, 0, AtlasRfBrain.OUTPUT_FLOATS);
            return true;
        } catch (Throwable err) {
            Log.w(TAG, "LiteRT inference failed: " + err.getClass().getSimpleName());
            return false;
        }
    }

    @Override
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
