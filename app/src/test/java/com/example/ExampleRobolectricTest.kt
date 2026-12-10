package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.rbx.data.PlaceRepository
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.engine.PhysicsWorld
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("BloxForge", appName)
  }

  @Test
  fun `all bundled rbxl and rbxlx places discover and load cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val repo = PlaceRepository(context)
    val bundled = repo.bundledPlaces
    val paths = bundled.mapNotNull { it.assetPath }
    assertTrue("Expected Hm...rbxl to be bundled by default: $paths", "places/Hm...rbxl" in paths)
    assertTrue("Expected some game.rbxl to be bundled by default: $paths", "places/some game.rbxl" in paths)
    assertEquals(5, bundled.size)

    runBlocking {
      for (item in bundled) {
        val loaded = repo.loadPlace(item)
        assertTrue("Failed loading ${item.assetPath}: ${loaded.exceptionOrNull()?.stackTraceToString()}", loaded.isSuccess)
        val place = loaded.getOrThrow()
        assertTrue("Expected non-zero parts for ${item.assetPath}", place.allParts.isNotEmpty())
        assertTrue("Unexpected warnings for ${item.assetPath}: ${place.warnings}", place.warnings.isEmpty())
        val physics = PhysicsWorld(place)
        val scriptErrors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
          if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) {
            scriptErrors.add("$src: $msg")
          }
        })
        runtime.startAllScripts()
        repeat(5) {
          runtime.step(0.016f)
          physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        runtime.stop()
        assertTrue("Unexpected script errors for ${item.assetPath}: $scriptErrors", scriptErrors.isEmpty())
      }
    }
  }
}
