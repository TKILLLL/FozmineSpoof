package org.phantam.fozminespoofcore.ai.model;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable recorded player motion snippet bound to its observation {@link ContextVector} and action tag.
 */
public final class MotionClip {

    private static final int MAX_SERIALIZED_FRAMES = 10_000;

    /**
     * Single sampled tick of player movement and input deltas, sanitized against non-finite floats.
     */
    public record TickFrame(
            float deltaYaw,
            float deltaPitch,
            float forwardDelta,
            float strafeDelta,
            boolean jumping,
            boolean sprinting,
            boolean sneaking,
            boolean swinging
    ) {
        public TickFrame {
            deltaYaw = sanitizeFloat(deltaYaw);
            deltaPitch = sanitizeFloat(deltaPitch);
            forwardDelta = sanitizeFloat(forwardDelta);
            strafeDelta = sanitizeFloat(strafeDelta);
        }

        private static float sanitizeFloat(float value) {
            return Float.isFinite(value) ? value : 0.0f;
        }

        public void writeTo(DataOutput out) throws IOException {
            out.writeFloat(deltaYaw);
            out.writeFloat(deltaPitch);
            out.writeFloat(forwardDelta);
            out.writeFloat(strafeDelta);
            out.writeBoolean(jumping);
            out.writeBoolean(sprinting);
            out.writeBoolean(sneaking);
            out.writeBoolean(swinging);
        }

        public static TickFrame readFrom(DataInput in) throws IOException {
            return new TickFrame(
                    in.readFloat(),
                    in.readFloat(),
                    in.readFloat(),
                    in.readFloat(),
                    in.readBoolean(),
                    in.readBoolean(),
                    in.readBoolean(),
                    in.readBoolean()
            );
        }
    }

    private final ContextVector context;
    private final String actionTag;
    private final long capturedAtMs;
    private final List<TickFrame> frames;

    public MotionClip(ContextVector context, String actionTag, long capturedAtMs, List<TickFrame> frames) {
        this.context = Objects.requireNonNull(context, "context");
        this.actionTag = (actionTag == null || actionTag.isBlank()) ? "IDLE" : actionTag.trim();
        this.capturedAtMs = Math.max(0L, capturedAtMs);
        if (frames == null || frames.isEmpty()) {
            this.frames = List.of();
        } else {
            List<TickFrame> copy = new ArrayList<>(frames.size());
            for (TickFrame frame : frames) {
                if (frame != null) {
                    copy.add(frame);
                }
            }
            this.frames = List.copyOf(copy);
        }
    }

    public ContextVector getContext() { return context; }
    public String getActionTag() { return actionTag; }
    public long getCapturedAtMs() { return capturedAtMs; }
    public List<TickFrame> getFrames() { return frames; }

    public void writeTo(DataOutput out) throws IOException {
        Objects.requireNonNull(out, "out");
        context.writeTo(out);
        out.writeUTF(actionTag);
        out.writeLong(capturedAtMs);
        out.writeInt(frames.size());
        for (TickFrame frame : frames) {
            frame.writeTo(out);
        }
    }

    public static MotionClip readFrom(DataInput in) throws IOException {
        Objects.requireNonNull(in, "in");
        ContextVector context = ContextVector.readFrom(in);
        String actionTag = in.readUTF();
        long capturedAtMs = in.readLong();
        int frameCount = in.readInt();
        if (frameCount < 0 || frameCount > MAX_SERIALIZED_FRAMES) {
            throw new IOException("Invalid MotionClip frame count: " + frameCount);
        }
        List<TickFrame> frames = new ArrayList<>(frameCount);
        for (int i = 0; i < frameCount; i++) {
            frames.add(TickFrame.readFrom(in));
        }
        return new MotionClip(context, actionTag, capturedAtMs, frames);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof MotionClip other)) return false;
        return capturedAtMs == other.capturedAtMs
                && context.equals(other.context)
                && actionTag.equals(other.actionTag)
                && frames.equals(other.frames);
    }

    @Override
    public int hashCode() {
        return Objects.hash(context, actionTag, capturedAtMs, frames);
    }

    @Override
    public String toString() {
        return "MotionClip{" +
                "context=" + context +
                ", actionTag='" + actionTag + '\'' +
                ", capturedAtMs=" + capturedAtMs +
                ", frames=" + frames.size() +
                '}';
    }
}
