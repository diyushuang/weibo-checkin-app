#!/usr/bin/env bash
# 架构依赖门禁：与 docs/architecture.md §1.1 的四条规则一一对应。
# 本地运行：bash tools/arch_gate.sh ；CI 在 build-apk.yml 里调用。
# 任何一条被破坏都以非零退出，错误格式与 GitHub Actions 注解兼容。
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FAIL=0

check() {
  local desc="$1"
  local pattern="$2"
  shift 2
  local hits
  hits="$(grep -rnE --include='*.kt' --include='*.kts' "$pattern" "$@" 2>/dev/null || true)"
  if [ -n "$hits" ]; then
    echo "::error::${desc}"
    echo "$hits" | head -20
    FAIL=1
  fi
}

# 1. :domain 不得依赖 :data（端口在 :core，实现在 :data，装配在 :app）
check "domain 依赖了 data：依赖倒置被破坏" 'project\(":data"\)' "$ROOT/domain/build.gradle.kts"

# 2. :core 不依赖任何上层模块
check "core 依赖了上层模块" 'project\(":(data|domain|app)"\)' "$ROOT/core/build.gradle.kts"

# 3. :domain 不引用 Android UI / Activity
check "domain 引用了 Android UI" 'androidx\.compose\.|android\.app\.Activity' "$ROOT/domain/src"

# 4. :data 不引用 UI 与 :domain / :app
check "data 依赖了 :app 或 :domain" 'project\(":(app|domain)"\)' "$ROOT/data/build.gradle.kts"
check "data 或 core 引用了 Compose UI" 'androidx\.compose\.' "$ROOT/data/src" "$ROOT/core/src"

if [ "$FAIL" -ne 0 ]; then
  echo "architecture gate: FAILED"
  exit 1
fi
echo "architecture gate: OK（4 条依赖规则全部通过）"
