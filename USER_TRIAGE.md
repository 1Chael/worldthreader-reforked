# USER_TRIAGE — `worldthreader:active`

`worldthreader:active` is **start-time only**. It is read once at server start
and fixed for that server's lifetime.

To disable Worldthreader:
1. Set `worldthreader:active=false` before server start (saved world gamerule;
   exact startup config key is not added).
2. **Restart the server.**
Do **not** toggle `worldthreader:active` live. A live `/gamerule
worldthreader:active false` does not stop already-running world threads. It only
prints `worldthreader:active changed to X; takes effect after restart; running as
Y` and sends player chat. 

Existing worlds saved `active=false` start single-threaded.

To re-enable, set `worldthreader:active=true` and restart. `worldthreader:debug`
remains runtime.

If a crash occurred after a live toggle, restore the previous config, restart,
and reproduce on a minimal server (Worldthreader only; then +C2ME; then +Ledger).
Report with exact versions + full stack. No new locks.
