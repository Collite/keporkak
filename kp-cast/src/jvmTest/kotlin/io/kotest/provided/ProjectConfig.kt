package io.kotest.provided

import io.kotest.core.config.AbstractProjectConfig
import io.kotest.core.extensions.Extension
import kp.spec.OwnThread
import kotlin.time.Duration

/**
 * The specs on the JVM keep the build's default timeout, as every module's do (S3.0 T4; KT-a S0.1 T3): `kp.spec.timeout`,
 * which the root build gives every test task — 5m, or what KP_SPEC_TIMEOUT says — and each case on a thread of its own
 * ([OwnThread], S3.10 T2). Here, in jvmTest: the native test binaries run no Kotest spec (architecture §3).
 */
object ProjectConfig : AbstractProjectConfig() {
    override val timeout: Duration? = System.getProperty("kp.spec.timeout")?.let(Duration::parse)
    override val extensions: List<Extension> = listOf(OwnThread(this))
}
