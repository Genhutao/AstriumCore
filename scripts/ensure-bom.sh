#!/usr/bin/env bash
# 确保所有 .ps1 为 UTF-8 带 BOM
#   PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 会直接语法错误。
# 用法：bash scripts/ensure-bom.sh [目标目录]
# 退出码：0 = 全部已带 BOM；1 = 仍有文件缺 BOM（修复失败）
set -u

root="${1:-$(cd "$(dirname "$0")/.." && pwd)}"

# 注意：本机 MSYS bash 对 `<(find ... -print0)` + `read -d ''` 组合行为异常
#（进程替换在首次 read 之后才执行），因此改用换行分割的 for 循环。
files=$(find "$root" -name '*.ps1' -type f -not -path '*/build/*')

old_ifs=$IFS
IFS=$'\n'
changed=0
for f in $files; do
  [ -f "$f" ] || continue
  head3=$(head -c 3 "$f" 2>/dev/null | od -An -tx1 | tr -d ' \n')
  if [ "$head3" != "efbbbf" ]; then
    printf '\xEF\xBB\xBF' | cat - "$f" > "$f.tmp" && mv "$f.tmp" "$f"
    echo "BOM added: ${f#$root/}"
    changed=$((changed + 1))
  fi
done
IFS=$old_ifs

# 复核
bad=0
IFS=$'\n'
for f in $files; do
  [ -f "$f" ] || continue
  head3=$(head -c 3 "$f" 2>/dev/null | od -An -tx1 | tr -d ' \n')
  if [ "$head3" != "efbbbf" ]; then
    echo "STILL MISSING BOM: $f"
    bad=$((bad + 1))
  fi
done
IFS=$old_ifs

echo "done. fixed=$changed missing=$bad"
[ "$bad" -eq 0 ]