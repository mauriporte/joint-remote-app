# Automate flow: Joint Remote permisos

Runs on the HyperOS phone and tablet (LlamaLab Automate, privileged service = ADB). Every 4 minutes, and on the first run after a restart:

1. Failure catch (a failure goes to the delay and is retried)
2. System setting set: Global `adb_wifi_enabled` = 1 (Wireless debugging, which the privileged service needs)
3. Shell command privileged: `appops set com.mau.remote 10008 allow` (MIUI Autostart)
4. Shell command privileged: `appops set com.mau.remote 10021 allow` (MIUI background start)
5. Delay 4 min, Exact, Awake device on (without Awake device, Android stretched a 5-min delay to 10 min), back to 1

Why: HyperOS sets both app-ops back to ignore after every Joint Remote install and at other times. With Autostart off it never restarts Joint Remote's process after a kill, and the accessibility service stays "crashed". An app can't set its own app-ops.

Import: Automate > ⋮ > Import > this file, then Start (grant the privileges it asks for).
