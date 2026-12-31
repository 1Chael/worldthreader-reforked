# STATE — autonomous run
- done: crash fix; Step1 timing; baseline 15 (12.35ms median); floor 9.7ms rough; torture PASS baseline/slot6/slot1
- experiments: slot-limit DISCARDED, heap3G DISCARDED, ring-off DISCARDED (3 consecutive fails -> STOP)
- kept: crash fix, tick timing, timestamp reuse (all on dev)
- next: human decision — barrier wake-up redesign is NEEDS REVIEW territory; nothing unblocked in experiment queue
- resume: git switch dev; this file + RESULTS.md
