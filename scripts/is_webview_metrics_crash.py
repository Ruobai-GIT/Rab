"""Recognize the API 36 16 KiB emulator's WebView 133 metrics crash, never a test pass."""
import re
import sys
from pathlib import Path


STORAGE = ("t03_extended_storage_channels_websql_serviceworker_concurrent_isolation"
           "(dev.m0browser.test.StorageAndNetworkBoundaryTest)")
IDENTITY = ("desktopAndMobileReflowTheBackgroundDocumentWithoutLosingItsDraft"
            "(dev.m0browser.test.BrowserIdentityTest)")


def matches(log: str, trace: str) -> bool:
    if ("Tests run: 2,  Failures: 1" in log and '"a14_network_report"' in log and
            f"1) {STORAGE}\njava.lang.AssertionError: view not alive for " in log):
        test = STORAGE
    elif ("Tests run: 4,  Failures: 1" in log and
          f"1) {IDENTITY}\njava.lang.IllegalArgumentException: Required value was null.\n"
          "\tat dev.m0browser.test.BrowserIdentityTest.awaitPage$lambda$" in log):
        test = IDENTITY
    else:
        return False
    # Restrict the stack and renderer death to the failing test in the same host.
    start = re.search(r" (\d+) +\d+ I TestRunner: started: " + re.escape(test), trace)
    if not start:
        return False
    host = start[1]
    window, end, _ = trace[start.end():].partition("TestRunner: failed: " + test)
    if not end or "TestRunner: finished:" in window or "FATAL EXCEPTION" in window:
        return False
    crash = re.search(r" (\d+) +(\d+) E cr_seccomp: nr=0x143 ", window)
    if not crash:
        return False
    pid, tid = crash.groups()
    stack = "\n".join(re.findall(rf" {pid} +{tid} F DEBUG +: (.*)", window[crash.end():]))
    return (f"pid: {pid}, tid: {tid}, name: Metrics Backgro  >>> com.google.android.webview:sandboxed_process" in stack
            and "signal 11 (SIGSEGV)" in stack and "art::KernelSupportsUffd()" in stack
            and "art::metrics::MetricsReporter::ReportMetrics()" in stack
            and re.search(rf" {host} +{host} E chromium: .*Renderer process \({pid}\) crash detected \(code 11\)",
                          window[crash.end():]) is not None)


if __name__ == "__main__":
    result = Path("test-results")
    if ((result / "sdk.txt").read_text().strip() != "36" or
            (result / "page_size.txt").read_text().strip() != "PAGE_SIZE=16384" or
            "versionName=133.0.6943.137" not in (result / "webview.txt").read_text()):
        sys.exit(1)
    sys.exit(0 if matches(Path(sys.argv[1]).read_text(errors="replace"),
                          Path(sys.argv[2]).read_text(errors="replace")) else 1)
