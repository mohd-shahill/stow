package app.reelsaver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uses the stp codes seen on post DgIxT9JG6no (photo 7, original 3024×4032) on 2026-11-26. */
class PhotoPickerTest {

    private fun url(stp: String) = "https://instagram.fdel64-1.fna.fbcdn.net/v/t51.82787-15/x_n.jpg?stp=$stp&_nc_ht=x&oh=1"

    // Measured sizes of each URL, in the order Instagram listed them.
    private val loggedOut = listOf(
        "dst-jpegr_e35_tt6", // 3024x4032
        "dst-jpegr_e35_p1080x1080_tt6", // 1080x1440
        "dst-jpegr_e35_p720x720_tt6",
        "dst-jpegr_e35_p640x640_sh2.08_tt6",
        "dst-jpegr_e35_s640x640_tt6",
        "dst-jpegr_e35_p320x320_tt6",
        "dst-jpegr_e35_s320x320_tt6",
        "c0.504.3024.3024a_dst-jpegr_e35_s1080x1080_tt6", // square crop
        "c0.504.3024.3024a_dst-jpegr_e35_s750x750_sh2.08_tt6",
        "c0.504.3024.3024a_dst-jpegr_e35_s150x150_tt6",
    ).map { PhotoPicker.Candidate(url(it)) }

    @Test
    fun picksOriginalWhenListedFirst() {
        val best = PhotoPicker.best(loggedOut)!!
        assertTrue(best.url.contains("stp=dst-jpegr_e35_tt6&"))
        assertTrue(best.isOriginal)
    }

    @Test
    fun picksOriginalWhenListedLast() {
        val best = PhotoPicker.best(loggedOut.reversed())!!
        assertTrue(best.url.contains("stp=dst-jpegr_e35_tt6&"))
    }

    @Test
    fun readsSizeCodes() {
        assertEquals(1080, loggedOut[1].sizeLimit)
        assertFalse(loggedOut[1].cropped)
        assertTrue(loggedOut[7].cropped)
        assertEquals(Int.MAX_VALUE, loggedOut[0].sizeLimit)
    }

    @Test
    fun withoutOriginalPicksLargestUncropped() {
        val best = PhotoPicker.best(loggedOut.drop(1).reversed())!!
        assertTrue(best.url.contains("p1080x1080"))
    }

    @Test
    fun usesRealSizesWhenGiven() {
        // Logged in, candidates come with width/height.
        val best = PhotoPicker.best(
            listOf(
                PhotoPicker.Candidate(url("dst-jpg_e35_p1080x1080_tt6"), 1080, 1440),
                PhotoPicker.Candidate(url("dst-jpg_e35_tt6"), 1440, 1920),
                PhotoPicker.Candidate(url("c0.180.1440.1440a_dst-jpg_e35_s1080x1080_tt6"), 1080, 1080),
            )
        )!!
        assertEquals(1440, best.width)
    }

    @Test
    fun decodesEncodedStp() {
        val c = PhotoPicker.Candidate("https://x/y.jpg?stp=c0.504.3024.3024a%5Fdst-jpg%5Fs640x640&oh=1")
        assertTrue(c.cropped)
        assertEquals(640, c.sizeLimit)
    }
}
