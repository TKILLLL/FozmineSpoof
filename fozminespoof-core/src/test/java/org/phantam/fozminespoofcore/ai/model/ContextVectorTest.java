package org.phantam.fozminespoofcore.ai.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ContextVectorTest {

    @Test
    @DisplayName("Clamps all 6 dimensions to [0.0, 1.0] including NaN and infinities")
    void testClampingAndNonFiniteSanitization() {
        ContextVector vec = new ContextVector(
                -0.5,
                1.75,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY,
                ContextVector.HeldItemCategory.WEAPON.getValue()
        );

        assertEquals(0.0, vec.getHealthRatio(), 1e-9);
        assertEquals(1.0, vec.getFoodRatio(), 1e-9);
        assertEquals(0.0, vec.getNearestEntityDist(), 1e-9);
        assertEquals(1.0, vec.getNearestEntityType(), 1e-9);
        assertEquals(0.0, vec.getFrontBlocked(), 1e-9);
        assertEquals(0.66, vec.getHeldItemCategory(), 1e-9);
    }

    @Test
    @DisplayName("Enum overload maps frontBlocked and HeldItemCategory values accurately")
    void testEnumOverload() {
        ContextVector vec = new ContextVector(
                0.8, 0.9, 0.25, 0.5, true, ContextVector.HeldItemCategory.TOOL
        );

        assertEquals(1.0, vec.getFrontBlocked(), 1e-9);
        assertEquals(0.33, vec.getHeldItemCategory(), 1e-9);
        assertEquals(0.0, ContextVector.HeldItemCategory.EMPTY.getValue(), 1e-9);
        assertEquals(0.33, ContextVector.HeldItemCategory.TOOL.getValue(), 1e-9);
        assertEquals(0.66, ContextVector.HeldItemCategory.WEAPON.getValue(), 1e-9);
        assertEquals(1.0, ContextVector.HeldItemCategory.FOOD.getValue(), 1e-9);
    }

    @Test
    @DisplayName("Computes Euclidean squared distance and distance accurately")
    void testDistanceCalculations() {
        ContextVector a = new ContextVector(0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        ContextVector b = new ContextVector(0.3, 0.4, 0.0, 0.0, 0.0, 0.0);

        assertEquals(0.25, a.distanceSquaredTo(b), 1e-9);
        assertEquals(0.5, a.distanceTo(b), 1e-9);
        assertEquals(0.0, a.distanceTo(a), 1e-9);
    }

    @Test
    @DisplayName("Binary writeTo and readFrom round-trips losslessly")
    void testBinaryRoundTrip() throws Exception {
        ContextVector original = new ContextVector(0.75, 0.6, 0.12, 0.5, 1.0, 0.66);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            original.writeTo(out);
        }

        ContextVector decoded;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
            decoded = ContextVector.readFrom(in);
        }

        assertEquals(original, decoded);
        assertEquals(original.hashCode(), decoded.hashCode());
    }
}
