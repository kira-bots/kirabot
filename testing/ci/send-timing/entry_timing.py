"""Run within Xcode LLDB on the diagnostic simulator runner."""
import os
import time
from pathlib import Path

import lldb

def measure(debugger):
    out = Path(os.environ["RUNNER_TEMP"]) / "kira-ui/evidence/send-timing"
    debugger.SetAsync(False)
    target = debugger.CreateTarget("")
    error = lldb.SBError()
    process = target.AttachToProcessWithID(debugger.GetListener(), int(os.environ["KIRA_DIAG_PID"]), error)
    if error.Fail():
        raise RuntimeError("Could not attach to the simulator app")
    try:
        breakpoint = target.BreakpointCreateByRegex(r"^kfun:dev\.kira\.app\.KiraAppController#sendMessageAsync\(kotlin\.String\)")
        if breakpoint.GetNumLocations() != 1:
            raise RuntimeError("Expected one controller send entry symbol")
        breakpoint.SetOneShot(True)
        (out / "armed").touch()
        if process.Continue().Fail():
            raise RuntimeError("Failed to resume the simulator app")
        timestamp = time.time_ns()
        if not any(t.GetStopReason() == lldb.eStopReasonBreakpoint and
                   t.GetStopReasonDataAtIndex(0) == breakpoint.GetID() for t in process):
            raise RuntimeError("The simulator stopped outside the requested breakpoint")
        (out / "entry-ns").write_text(str(timestamp))
    finally:
        process.Detach()  # resumes Kira immediately
