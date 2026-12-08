import unittest
from run_native_journey import finished_turn


class NativeAgentProtocolTest(unittest.TestCase):
    def test_native_ready_is_orchestration_completion_but_waiting_or_blocked_is_not(self):
        self.assertTrue(finished_turn({"state": "READY", "phase": "COMPLETED", "tasks": [{"state": "COMPLETED"}]}))
        self.assertFalse(finished_turn({"state": "WAITING_EXECUTION", "phase": "EXECUTING", "tasks": [{"state": "PENDING"}]}))
        self.assertFalse(finished_turn({"state": "READY", "phase": "COMPLETED", "tasks": [{"state": "BLOCKED"}]}))
        self.assertFalse(finished_turn({"state": "READY", "phase": "COMPLETED", "tasks": []}))


if __name__ == "__main__": unittest.main()
