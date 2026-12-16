# Playwright check scripts for D.U.M.M.Y (mocks only: the sandbox cannot reach Groq/Google/Fish)
Run from a folder where `require('playwright')` works. Each prints "no errors" / `[]` when fine.
Page script syntax check: extract the longest <script> of index.html to a file, then `node --check` it.
Some scripts have hard-coded paths (/home/claude/d.u.m.m.y/index.html, /tmp/claude-0/pw): adjust if needed.
