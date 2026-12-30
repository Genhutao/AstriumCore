"""Startup barrier for host probes that use --hold-seconds on a local process."""
import time


def wait_for_host(proc, log_path, timeout=180.0):
    """Wait until bootstrap, initial ticks and the listener are online, or report a real failure.

    The host opens its port before the JVM is ready. main.cpp explicitly flushes
    the hold message at the beginning of the timed serving window.
    """
    deadline = time.monotonic() + timeout
    tail = b''
    with log_path.open('rb') as log:
        while time.monotonic() < deadline:
            data = log.read(65536)
            if data:
                tail += data
                if b'[host] holding for ' in tail:
                    return
                tail = tail[-1200:]
                continue
            if proc.poll() is not None:
                break
            time.sleep(0.1)
    reason = f'exited {proc.returncode}' if proc.returncode is not None else f'timed out after {timeout:g}s'
    raise RuntimeError(f'{log_path}: host startup {reason}\n{tail.decode("utf8", errors="replace")}')
