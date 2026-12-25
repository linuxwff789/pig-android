package com.linuxwff.pigapp

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallAndReceiverTest {
    @Test
    fun installCommandIsShortAndVerifiesEmbeddedScriptHash() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val asset = app.assets.open("install-termux.sh").use { it.readBytes() }
        assertTrue(asset.isNotEmpty())
        val sha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(asset)
            .joinToString("") { "%02x".format(it) }
        val command = RelayLauncher.installCommandForCheck(
            "/sdcard/Download/Pig/pig-install-termux.sh",
            sha,
            "v1.1.74.16",
        )
        assertFalse("installer must not curl from the network", command.contains("curl"))
        assertTrue("command must stay short", command.length < 400)
        assertTrue(command.contains("/sdcard/Download/Pig/pig-install-termux.sh"))
        assertTrue(command.contains(sha))
        assertTrue(command.contains("sha256sum"))
    }

    @Test
    fun receiverRejectsWrongActionAndUnknownKind() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val receiver = RunCommandReceiver()
        receiver.onReceive(app, Intent("com.example.WRONG").putExtra("kind", RunCommandReceiver.KIND_RELAY))
        receiver.onReceive(
            app,
            Intent(RunCommandReceiver.ACTION_RESULT).putExtra("kind", "evil"),
        )
        val none = runBlocking {
            withTimeoutOrNull(200) { RunCommandFeedback.outcomes.first() }
        }
        assertNull("invalid broadcasts must not emit", none)
    }

    @Test
    fun receiverAcceptsValidResult() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val collector = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(1000) { RunCommandFeedback.outcomes.first() }
        }
        val result = Bundle().apply {
            putInt("exitCode", 0)
            putString("stdout", "ok")
            putString("stderr", "")
            putString("errmsg", "")
        }
        val intent = Intent(RunCommandReceiver.ACTION_RESULT)
            .putExtra("kind", RunCommandReceiver.KIND_RELAY)
            .putExtra("result", result)
        RunCommandReceiver().onReceive(app, intent)
        val outcome = collector.await()
        assertNotNull(outcome)
        assertEquals(RunCommandReceiver.KIND_RELAY, outcome!!.kind)
        assertEquals(0, outcome.exitCode)
        assertFalse(outcome.failed)
    }
}
