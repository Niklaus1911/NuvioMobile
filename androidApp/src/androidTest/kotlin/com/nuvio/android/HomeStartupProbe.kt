package com.nuvio.android

import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.addons.AddAddonResult
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.home.*
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val ROWS = 6
private const val SLOW_MS = 2500L
private fun now() = SystemClock.elapsedRealtime()

private class Sample(val delayFourth: Boolean, val slowFirst: Boolean = false, val prefix: String = "probe") {
    val starts = AtomicLongArray(ROWS + 1)
    val replies = AtomicLongArray(ROWS + 1)
    val count = AtomicInteger()
    val inflight = AtomicInteger()
    val peak = AtomicInteger()
    val first = AtomicLong()
    val done = AtomicLong()
    val tappedAt = AtomicLong()
    val picked = AtomicReference<String>()
    val wrongHero = AtomicReference<String>()
}

/** One loopback addon. Each incoming catalog gets its own worker, independent of request order. */
private class CatalogServer : Closeable {
    private val listener = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    private val workers = Executors.newCachedThreadPool()
    val url = "http://127.0.0.1:${listener.localPort}/manifest.json"
    val failure = AtomicReference<Throwable>()
    @Volatile var sample = Sample(false)

    init {
        workers.execute {
            try {
                while (!listener.isClosed) {
                    val socket = listener.accept()
                    workers.execute {
                        try {
                            socket.use { serve(it) }
                        } catch (e: Throwable) {
                            failure.compareAndSet(null, e)
                        }
                    }
                }
            } catch (e: SocketException) {
                if (!listener.isClosed) failure.compareAndSet(null, e)
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 10000
        val input = socket.getInputStream().bufferedReader()
        val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
        while (!input.readLine().isNullOrEmpty()) { /* drain headers */ }
        val payload = if (path == "/manifest.json") {
            val catalogs = (1..ROWS).joinToString(",") {
                """{"type":"movie","id":"c$it","name":"Row $it"}"""
            }
            """{"id":"probe5147","name":"Local fixture","version":"1.0.0","types":["movie"],"resources":["catalog"],"catalogs":[$catalogs]}"""
        } else {
            val id = path.removePrefix("/catalog/movie/c").removeSuffix(".json").toInt()
            check(id in 1..ROWS) { path }
            val run = sample
            check(run.starts.compareAndSet(id, 0, now())) { "Duplicate request $path" }
            run.count.incrementAndGet()
            val active = run.inflight.incrementAndGet()
            run.peak.updateAndGet { previous -> maxOf(previous, active) }
            Thread.sleep(if ((id == 4 && run.delayFourth) || (id == 1 && run.slowFirst)) SLOW_MS else 75L)
            val poster = "android.resource://android/${android.R.drawable.ic_menu_gallery}"
            run.replies.set(id, now())
            run.inflight.decrementAndGet()
            """{"metas":[{"id":"${run.prefix}-$id","name":"Probe $id","type":"movie","poster":"$poster"}]}"""
        }
        val bytes = payload.toByteArray()
        val out = socket.getOutputStream()
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(bytes)
        out.flush()
    }

    override fun close() {
        listener.close()
        workers.shutdownNow()
    }
}

@RunWith(AndroidJUnit4::class)
class HomeStartupProbe {
    @get:Rule val compose = createComposeRule()

    @Test
    fun compareHome() {
        val pairs = InstrumentationRegistry.getArguments().getString("pairs")?.toIntOrNull()?.coerceIn(1, 10) ?: 3
        val auth = AuthRepository.state.value
        check(auth !is AuthState.Authenticated || auth.isAnonymous) { "Use a fresh guest install" }
        AddonRepository.initialize()
        check(AddonRepository.uiState.value.addons.isEmpty()) { "Use a fresh debug install" }
        CatalogServer().use { server ->
            val result = runBlocking { AddonRepository.addAddon(server.url) }
            check(result is AddAddonResult.Success) { "Local manifest failed: $result, ${server.failure.get()}" }
            val settings = HomeCatalogSettingsRepository
            val previous = settings.uiState.value
            val display = mutableStateOf<Pair<Boolean, Sample>?>(null)
            try {
                val addons = AddonRepository.uiState.value.addons
                val defs = buildHomeCatalogDefinitions(addons)
                check(defs.size == ROWS) { defs.map { it.key } }
                settings.syncCatalogs(addons, defs)
                settings.setHeroEnabled(false)
                compose.setContent {
                    NuvioTheme {
                        display.value?.let { (baseline, sample) ->
                            key(sample) {
                                HomeScreen(
                                    probeState = if (baseline) BaselineHomeRepository.uiState else HomeRepository.uiState,
                                    onPosterClick = { poster ->
                                        sample.picked.set(poster.id)
                                        sample.tappedAt.set(now())
                                    },
                                )
                            }
                        }
                    }
                }

                fun measure(baseline: Boolean, scenario: String, pair: Int) {
                    val hero = scenario == "hero"
                    val run = Sample(scenario == "slow" || hero, slowFirst = scenario == "leading")
                    val state = if (baseline) BaselineHomeRepository.uiState else HomeRepository.uiState
                    val version = if (baseline) "baseline" else "candidate"
                    compose.runOnIdle {
                        BaselineHomeRepository.clear()
                        HomeRepository.clear()
                        server.sample = run
                        if (!hero) display.value = baseline to run
                    }
                    compose.waitForIdle()
                    check(state.value.sections.isEmpty())
                    val observer = CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
                        state.collect { current ->
                            if (current.sections.isNotEmpty()) {
                                run.first.compareAndSet(0, now())
                                if (!current.isLoading) run.done.compareAndSet(0, now())
                            }
                            if (current.heroItems.any { !hero || it.id != "probe-4" }) {
                                run.wrongHero.set(current.heroItems.joinToString { it.id })
                            }
                        }
                    }
                    try {
                        val started = now()
                        if (baseline) BaselineHomeRepository.refresh(addons, definitions = defs)
                        else HomeRepository.refresh(addons, definitions = defs)
                        var visible = 0L
                        if (!hero) {
                            val target = if (run.slowFirst) 2 else 1
                            val matcher = hasContentDescription("Probe $target") and hasClickAction()
                            compose.waitUntil(15000L) {
                                server.failure.get()?.let { throw it }
                                compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
                            }
                            val poster = compose.onNode(matcher).assertIsDisplayed()
                            visible = now() - started
                            poster.performTouchInput { click() }
                            compose.waitUntil(3000L) { run.tappedAt.get() > 0 }
                            check(run.picked.get() == "probe-$target") { "Wrong poster ${run.picked.get()}" }
                        }
                        compose.waitUntil(15000L) {
                            server.failure.get()?.let { throw it }
                            run.done.get() > 0
                        }
                        val final = state.value
                        check(!final.isLoading && final.errorMessage == null) { final }
                        check(final.sections.map { it.key } == defs.map { it.key }) { final.sections.map { it.key } }
                        check(final.sections.map { it.items.single().id } == (1..ROWS).map { "probe-$it" })
                        check(run.wrongHero.get() == null) { "Unexpected hero: ${run.wrongHero.get()}" }
                        if (hero) check(final.heroItems.single().id == "probe-4") else check(final.heroItems.isEmpty())
                        check(run.count.get() == ROWS && run.peak.get() <= 4) { "Request count or parallelism" }
                        val fifth = run.starts.get(5) - started
                        val fourthReply = run.replies.get(4) - started
                        if (run.slowFirst) {
                            check(run.tappedAt.get() < run.replies.get(1)) { "No early tap on second row" }
                            compose.waitForIdle()
                            compose.onNode(hasContentDescription("Probe 1") and hasClickAction()).assertIsDisplayed()
                        }
                        val tap = if (hero) 0L else run.tappedAt.get() - started
                        val first = run.first.get() - started
                        val complete = run.done.get() - started
                        val report = "HOME5147 case=$scenario pair=$pair version=$version firstMs=$first " +
                            "visibleMs=$visible tapMs=$tap fifthMs=$fifth fourthReplyMs=$fourthReply " +
                            "completeMs=$complete requests=${run.count.get()} peak=${run.peak.get()}"
                        android.util.Log.i("HomeStartupProbe", report)
                        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                            putString("stream", "\n$report\n")
                        })
                        if (run.delayFourth) {
                            check((fifth < fourthReply) == !baseline) { report }
                            check((first < fourthReply) == !baseline) { report }
                            if (!hero) check((tap < fourthReply) == !baseline) { report }
                        }
                    } finally {
                        observer.cancel()
                        compose.runOnIdle { display.value = null }
                        compose.waitForIdle()
                    }
                }

                measure(true, "warmup", 0)
                measure(false, "warmup", 0)
                for (pair in 1..pairs) {
                    for (case in listOf("fast", "slow")) {
                        val baselineFirst = (pair % 2 == 1) == (case == "slow")
                        measure(baselineFirst, case, pair)
                        measure(!baselineFirst, case, pair)
                    }
                }

                measure(false, "leading", 0)

                // Replace a pending request with a forced refresh of the same key.
                HomeRepository.clear()
                val original = Sample(true, prefix = "obsolete")
                val replacement = Sample(false, prefix = "fresh")
                val one = listOf(defs[3])
                server.sample = original
                HomeRepository.refresh(addons, definitions = one)
                compose.waitUntil(5000L) { original.starts.get(4) > 0 }
                server.sample = replacement
                HomeRepository.refresh(addons, force = true, definitions = one)
                compose.waitUntil(5000L) { !HomeRepository.uiState.value.isLoading }
                check(HomeRepository.uiState.value.sections.single().items.single().id == "fresh-4")
                compose.waitUntil(5000L) { original.replies.get(4) > 0 }
                SystemClock.sleep(150)
                check(HomeRepository.uiState.value.sections.single().items.single().id == "fresh-4")
                check(original.count.get() == 1 && replacement.count.get() == 1)

                // Isolate hero selection from the grid benchmark. The only configured source is slow.
                HomeRepository.clear()
                defs.forEach { settings.setHeroSourceEnabled(it.key, false) }
                settings.setHeroSourceEnabled(defs[3].key, true)
                settings.setHeroEnabled(true)
                measure(false, "hero", 0)
            } finally {
                compose.runOnIdle { display.value = null }
                compose.waitForIdle()
                HomeRepository.clear()
                BaselineHomeRepository.clear()
                settings.setHeroEnabled(previous.heroEnabled)
                AddonRepository.removeAddon(server.url)
                settings.syncCatalogs(AddonRepository.uiState.value.addons)
            }
        }
    }
}
