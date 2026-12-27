package kp.cli

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * The daemon's socket (contracts.md §6; KP S5.15 T3): the one place the two clients could differ silently and send a signed
 * command to no daemon. Each branch of `scripts/kp`'s `socket_path` has its case here; tests/test_kp_client.py holds the
 * Python client to the same cases.
 */
class TheSocketPathSpec : FunSpec({
    fun path(uid: Long, vararg environment: Pair<String, String>) = socketPath(environment.toMap()::get, uid)

    test("KP_SOCKET is the socket, whoever asks") {
        path(1000, "KP_SOCKET" to "/tmp/x/kp.sock", "XDG_RUNTIME_DIR" to "/run/user/1000") shouldBe "/tmp/x/kp.sock"
        path(0, "KP_SOCKET" to "/tmp/x/kp.sock", "SUDO_UID" to "1000") shouldBe "/tmp/x/kp.sock"
    }

    test("an empty KP_SOCKET is none") {
        path(1000, "KP_SOCKET" to "", "XDG_RUNTIME_DIR" to "/run/user/1000") shouldBe "/run/user/1000/keporkak/kp.sock"
    }

    test("else the caller's runtime folder: XDG_RUNTIME_DIR") {
        path(1000, "XDG_RUNTIME_DIR" to "/tmp/run") shouldBe "/tmp/run/keporkak/kp.sock"
        path(1000, "XDG_RUNTIME_DIR" to "/tmp/run/") shouldBe "/tmp/run/keporkak/kp.sock"
    }

    test("else /run/user/<uid>: no XDG_RUNTIME_DIR, or an empty one") {
        path(1000) shouldBe "/run/user/1000/keporkak/kp.sock"
        path(1000, "XDG_RUNTIME_DIR" to "") shouldBe "/run/user/1000/keporkak/kp.sock"
    }

    test("under root with SUDO_UID: the caller's /run/user/<SUDO_UID>, whatever XDG_RUNTIME_DIR says") {
        path(0, "SUDO_UID" to "1000", "XDG_RUNTIME_DIR" to "/run/user/0") shouldBe "/run/user/1000/keporkak/kp.sock"
        path(0, "SUDO_UID" to "1000") shouldBe "/run/user/1000/keporkak/kp.sock"
        path(0, "SUDO_UID" to "01000", "XDG_RUNTIME_DIR" to "/run/user/0") shouldBe "/run/user/1000/keporkak/kp.sock"
    }

    test("under root, SUDO_UID 0 is root's own: XDG_RUNTIME_DIR stands") {
        path(0, "SUDO_UID" to "0", "XDG_RUNTIME_DIR" to "/run/user/0") shouldBe "/run/user/0/keporkak/kp.sock"
    }

    test("SUDO_UID is read under root only: another user's SUDO_UID is passed over") {
        path(1000, "SUDO_UID" to "1001", "XDG_RUNTIME_DIR" to "/tmp/run") shouldBe "/tmp/run/keporkak/kp.sock"
    }

    test("a SUDO_UID that is not digits is passed over: root's own runtime folder") {
        path(0, "SUDO_UID" to "bora", "XDG_RUNTIME_DIR" to "/run/user/0") shouldBe "/run/user/0/keporkak/kp.sock"
        path(0, "SUDO_UID" to "", "XDG_RUNTIME_DIR" to "/run/user/0") shouldBe "/run/user/0/keporkak/kp.sock"
        path(0, "SUDO_UID" to "-1") shouldBe "/run/user/0/keporkak/kp.sock"
    }
})
