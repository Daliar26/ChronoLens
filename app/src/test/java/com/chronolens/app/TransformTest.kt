package com.chronolens.app
import com.chronolens.app.domain.model.TransformParams
import org.junit.Assert.assertEquals
import org.junit.Test

class TransformTest {
    @Test
    fun defaultTransform_isNeutral() {
        val t = TransformParams()
        assertEquals(1.0f, t.scale, 0.001f)
        assertEquals(0f, t.rotationDeg, 0.001f)
    }
}
