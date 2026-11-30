package app.sovervox.assistant.voice;

import kotlin.jvm.functions.Function1;

/**
 * Java callback bridge for sherpa-onnx OfflineTts.generateWithConfigAndCallback.
 *
 * sherpa-onnx's JNI (v1.13.8) looks up {@code invoke([F)Ljava/lang/Integer;} directly on the callback class.
 * Kotlin 2.x lambdas compile via invokedynamic with only erased {@code invoke(Object)Object}, which fails
 * JNI lookup. This Java class declares the exact un-erased signature so audio streams sentence-by-sentence
 * as soon as the first sentence is synthesized.
 */
public final class TtsStreamCallback implements Function1<float[], Integer> {
    private static final Integer CONTINUE = 1;
    private static final Integer STOP = 0;

    public interface Sink {
        boolean onSamples(float[] samples);
    }

    private final Sink sink;
    private volatile Throwable failure;

    public TtsStreamCallback(Sink sink) {
        this.sink = sink;
    }

    @Override
    public Integer invoke(float[] samples) {
        if (samples == null || failure != null) return STOP;
        try {
            return sink.onSamples(samples) ? CONTINUE : STOP;
        } catch (Throwable t) {
            if (t instanceof InterruptedException) Thread.currentThread().interrupt();
            failure = t;
            return STOP;
        }
    }

    public Throwable failure() {
        return failure;
    }
}
