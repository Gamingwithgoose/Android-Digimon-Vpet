# Required original firmware

Place your own unmodified 16,384-byte firmware dumps here. Rename the files exactly as follows:

| Filename | SHA-256 |
| --- | --- |
| V1.bin | eac3c98bf623cfcfb751b165e0707de43216b745e4abbf5621cd37e169dbb2d9 |
| V2.bin | 9a8458c11c66d3e71a7b94bc426eb791a2404be1b8e4c925b42290a8cb3330c7 |
| V3.bin | 059df7ee74de7e26a9df7f9d82bcd87af4c47af180728e44f3c3d056289db3 |

All three are required even when building just one version, because native cross-version battles simulate both firmware revisions. The build will reject a mismatched dump instead of silently patching an unknown revision. Check a file using PowerShell Get-FileHash -Algorithm SHA256. No firmware is included, and the files in this directory are excluded from Git.
