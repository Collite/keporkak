"""The office check's ACP turn reads every line an agent writes (D-303, D-309): an agent that writes a turn's updates and its
answer in one write — as a fast one does — is heard whole. Before, the second line stayed in a buffered reader while `select`
waited on the empty pipe to the deadline: "no answer to session/prompt", by chance, in CI. No `bwrap`, no JVM: the agent is a
few lines of Python on a pipe."""
import importlib.util
import subprocess
import sys
import time
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("office_check", ROOT / "scripts/office-check.py")
office_check = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(office_check)

# An agent that answers each request with one write: for a prompt, a tool call's result and the turn's end together.
AGENT = r'''
import json, os, sys
for line in sys.stdin:
    asked = json.loads(line)
    answers = []
    if asked["method"] == "initialize": result = {"protocolVersion": 1}
    elif asked["method"] == "session/new": result = {"sessionId": "s-1"}
    else:
        result = {"stopReason": "end_turn"}
        answers.append({"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": "s-1", "update": {
            "sessionUpdate": "tool_call_update", "content": [{"type": "content", "content": {"type": "text", "text": "hidden /somewhere\n"}}]}}})
    answers.append({"jsonrpc": "2.0", "id": asked["id"], "result": result})
    os.write(1, "".join(json.dumps(answer) + "\n" for answer in answers).encode())
'''


class TheOfficeCheckReadsEveryAnswer(unittest.TestCase):
    def test_a_turns_update_and_its_answer_written_at_once_are_both_read(self):
        process = subprocess.Popen([sys.executable, "-c", AGENT], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        try:
            stop, said = office_check.acp_turn(process, Path("."), time.monotonic() + 20)
        finally:
            process.stdin.close()
            process.wait(timeout=20)
            process.stdout.close()
            process.stderr.close()
        self.assertEqual((stop, said), ("end_turn", "hidden /somewhere\n"))


if __name__ == "__main__":
    unittest.main()
