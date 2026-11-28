package org.phantam.fozminespoofcore.ai.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MotionClipTest {

    @Test
    @DisplayName("TickFrame sanitizes NaN and Infinite float values to 0.0f")
    void testTickFrameSanitization() {
        MotionClip.TickFrame frame = new MotionClip.TickFrame(
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                -0.28f,
                true,
                true,
                false,
                true
        );

        assertEquals(0.0f, frame.deltaYaw());
        assertEquals(0.0f, frame.deltaPitch());
        assertEquals(0.0f, frame.forwardDelta());
        assertEquals(-0.28f, frame.strafeDelta());
        assertTrue(frame.jumping());
        assertTrue(frame.sprinting());
        assertFalse(frame.sneaking());
        assertTrue(frame.swinging());
    }

    @Test
    @DisplayName("MotionClip defensively copies frames and stays immutable")
    void testImmutability() {
        ContextVector ctx = new ContextVector(1.0, 0.9, 0.4, 0.5, 0.0, 0.66);
        List<MotionClip.TickFrame> mutable = new ArrayList<>();
        mutable.add(new MotionClip.TickFrame(2.5f, -1.0f, 0.215f, 0.0f, false, false, false, false));

        MotionClip clip = new MotionClip(ctx, "COMBAT_STRAFE", 123456789L, mutable);
        mutable.clear();

        assertEquals(1, clip.getFrames().size());
        assertThrows(UnsupportedOperationException.class, () -> clip.getFrames().clear());
    }

    @Test
    @DisplayName("Binary writeTo and readFrom round-trips MotionClip and rejects corrupt frame counts")
    void testBinaryRoundTripAndValidation() throws Exception {
        ContextVector ctx = new ContextVector(0.85, 0.75, 0.2, 1.0, 0.0, 0.66);
        List<MotionClip.TickFrame> frames = List.of(
                new MotionClip.TickFrame(4.5f, -1.25f, 0.28f, 0.14f, true, true, false, true),
                new MotionClip.TickFrame(-3.0f, 0.5f, 0.215f, -0.10f, false, true, false, false)
        );
        MotionClip original = new MotionClip(ctx, "ATTACK", 1700000000000L, frames);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            original.writeTo(out);
        }

        MotionClip decoded;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            decoded = MotionClip.readFrom(in);
        }

        assertEquals(original, decoded);
        assertEquals(original.hashCode(), decoded.hashCode());

        // Corrupt negative frame count must throw IOException
        ByteArrayOutputStream bad = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bad)) {
            ctx.writeTo(out);
            out.writeUTF("IDLE");
            out.writeLong(100L);
            out.writeInt(-5);
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bad.toByteArray()))) {
            assertThrows(IOException.class, () -> MotionClip.readFrom(in));
        }
    }
}
