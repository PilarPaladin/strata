package com.agxdarkroom.export

import com.agxdarkroom.nativebridge.DarkroomRenderRequest
import com.agxdarkroom.nativebridge.FilmStock
import com.agxdarkroom.nativebridge.LensProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class ExportExifFormatterTest {

    @Test
    fun `formats Superia 400 and Disposable 30mm f10 exactly per v0_1_2 spec`() {
        val desc = ExportExifFormatter.formatRecipeDescription(
            stock = FilmStock.SUPERIA_400,
            lensProfile = LensProfile.DISPOSABLE_30,
            opticalStopF = 2.0f, // fixed f/10 lens ignores lower stop
            pushPullStops = 0.0f
        )
        assertEquals(
            "Strata | Stock: Superia X-TRA 400 | Lens: 30mm f/10 Plastic Disposable | Push/Pull: 0.0 EV",
            desc
        )
    }

    @Test
    fun `formats patent lens with virtual stop and signed Push Pull EV`() {
        val req = DarkroomRenderRequest(
            stock = FilmStock.PORTRA_400,
            lensProfileId = LensProfile.SUMMILUX_35.id,
            opticalStopF = 2.0f,
            pushPullStops = 1.0f
        )
        assertEquals(
            "Strata | Stock: Kodak Portra 400 | Lens: Leica Summilux-M 35mm f/1.4 @ f/2.0 | Push/Pull: +1.0 EV",
            ExportExifFormatter.formatRecipeDescription(req)
        )

        val pulled = DarkroomRenderRequest(
            stock = FilmStock.TRIX_400,
            lensProfileId = LensProfile.NATIVE_OFF.id,
            opticalStopF = 4.0f,
            pushPullStops = -1.0f
        )
        assertEquals(
            "Strata | Stock: Kodak Tri-X 400 | Lens: Native (Off) | Push/Pull: -1.0 EV",
            ExportExifFormatter.formatRecipeDescription(pulled)
        )
    }

    @Test
    fun `formats quarter-stop Push Pull EV and clamps out-of-range values`() {
        assertEquals("0.0 EV", ExportExifFormatter.formatPushPullEv(-0.001f))
        assertEquals("+1.5 EV", ExportExifFormatter.formatPushPullEv(1.5f))
        assertEquals("+0.25 EV", ExportExifFormatter.formatPushPullEv(0.25f))
        assertEquals("-2.0 EV", ExportExifFormatter.formatPushPullEv(-9.0f))
        assertEquals("+3.0 EV", ExportExifFormatter.formatPushPullEv(9.0f))
    }
}
