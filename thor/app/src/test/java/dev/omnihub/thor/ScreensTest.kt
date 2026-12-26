package dev.omnihub.thor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import dev.omnihub.thor.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowDisplayManager
import java.io.File
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi")
class ScreensTest {
    private val shots = System.getenv("THOR_SHOTS")?.let { File(it) }

    private fun big(root: File, path: String, mb: Int) {
        val f = File(root, path)
        f.parentFile!!.mkdirs()
        RandomAccessFile(f, "rw").use { it.setLength(mb.toLong() shl 20) }
    }

    private fun idle() {
        repeat(40) {
            Thread.sleep(25)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun shot(v: View, w: Int, h: Int, name: String) {
        val dir = shots ?: return
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idle()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        dir.mkdirs()
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun everyTabWorksOnTwoScreens() {
        ShadowDisplayManager.addDisplay("w620dp-h540dp-xhdpi")
        MainActivity.accessCheck = { true }
        val card = android.os.Environment.getExternalStorageDirectory()
        for ((p, mb) in listOf(
            "ROMs/ps2/Final Fantasy X (USA).iso" to 4100, "ROMs/ps2/Ico (Europe).iso" to 1300, "ROMs/switch/Celeste.nsp" to 1200,
            "ROMs/gc/Metroid Prime (USA).rvz" to 900, "ROMs/psp/Persona 3 Portable.cso" to 700, "ROMs/gba/Minish Cap (USA).gba" to 16,
            "ROMs/gba/Minish Cap (Europe).gba" to 16, "DCIM/Camera/clip.mp4" to 2300, "DCIM/Camera/shot.jpg" to 6, "Download/backup.zip" to 800,
            "Download/movie.mkv" to 1700, "Download/game.apk" to 250, "Music/album/track.flac" to 40, "Android/obb/pkg/main.obb" to 1100,
            "RetroArch/saves/Zelda.srm" to 1, "Download/broken.part" to 300,
        )) big(card, p, mb)

        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        app.getSharedPreferences("thor", 0).edit().clear().commit()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        val second = ShadowDialog.getShownDialogs().lastOrNull()
        assertNotNull("the second screen shows the list", second)

        fun press(code: Int) {
            a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun both(name: String) {
            shot(a.top, 1920, 1080, "$name-top")
            shot(a.pane, 1240, 1080, "$name-bottom")
        }

        both("01-home")
        // Every tab, with a few button presses on each.
        for (i in 1..13) {
            press(KeyEvent.KEYCODE_BUTTON_R1)
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            val tab = a.pane.title.text.toString().substringBefore(' ').lowercase()
            if (i < 13) both("%02d-%s".format(i + 1, tab))
            press(KeyEvent.KEYCODE_BUTTON_X)
            if (a.pane.overlayOpen) press(KeyEvent.KEYCODE_BUTTON_B)
        }
        // Map: drill in, rings, mark, move to trash.
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertTrue(a.pane.title.text.contains("·"))
        val first = a.pane.current!!.node!!
        assertEquals("ROMs", first.name)
        press(KeyEvent.KEYCODE_BUTTON_A)
        both("20-inside-roms")
        press(KeyEvent.KEYCODE_BUTTON_SELECT)
        both("21-rings")
        press(KeyEvent.KEYCODE_BUTTON_Y)
        press(KeyEvent.KEYCODE_BUTTON_X)
        assertTrue(a.pane.overlayOpen)
        both("22-actions")
        press(KeyEvent.KEYCODE_BUTTON_B)
    }
}
