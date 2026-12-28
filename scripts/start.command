#!/bin/bash
# Local Mac / Linux launcher. Keep the working directory next to the packaged JAR.
set -eu
cd "$(dirname "$0")"
if [[ ! -f order-recognition.jar ]]; then cd ..; fi
JAR=order-recognition.jar
if [[ ! -f "$JAR" ]]; then JAR=target/order-recognition.jar; fi
if [[ ! -f "$JAR" ]]; then printf '找不到 JAR，请在识别工程根目录运行 mvn clean verify。\n'; exit 1; fi
if [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/java" ]]; then JAVA="$JAVA_HOME/bin/java"; else JAVA=java; fi
JVER=$("$JAVA" -version 2>&1 | awk -F'"' '/version "/ {split($2,a,".");print a[1];exit}')
if ! [[ "$JVER" =~ ^[0-9]+$ ]] || [[ "$JVER" -lt 21 ]]; then
    printf '需要 Java 21 或 25。请先确认 java -version 或 JAVA_HOME。\n'
    exit 1
fi
export PORT="${PORT:-8080}"
if ! [[ "$PORT" =~ ^[1-9][0-9]{0,4}$ ]] || (( PORT > 65535 )); then echo "端口号无效"; exit 1; fi
export BIND_ADDRESS=127.0.0.1
MODE="${1:-demo}"
case "$MODE" in
demo)
    export ORDER_MODE=demo ORDER_BRIDGE_TOKEN='' ORDER_JOB_DIR='' ORDER_API_TOKEN=''
    export MODEL_NAME='' MODEL_ENDPOINT='' MODEL_API_KEY='' ORDER_CATALOG_DIR="$PWD/catalog"
    echo "演示模式 · 仅本机，使用随包虚构商品。不会调用模型。"
    ;;
live)
    export ORDER_MODE=live
    export ORDER_BRIDGE_TOKEN='' ORDER_JOB_DIR=''
    echo "在线模式 · 只提交获准材料。供应商可能计费。不要在聊天里发送密钥。"
    if [[ -z "${MODEL_ENDPOINT:-}" ]]; then read -r -p '完整 HTTPS 模型接口地址 > ' MODEL_ENDPOINT; fi
    if [[ -z "${MODEL_NAME:-}" ]]; then read -r -p '多模态模型 ID > ' MODEL_NAME; fi
    if [[ -z "${MODEL_API_KEY:-}" ]]; then read -r -s -p '供应商密钥（输入隐藏） > ' MODEL_API_KEY; echo; fi
    if [[ -z "${ORDER_API_TOKEN:-}" ]]; then read -r -s -p '自设网页访问口令（至少16位，输入隐藏） > ' ORDER_API_TOKEN; echo; fi
    if [[ "$MODEL_ENDPOINT" != https://* || -z "$MODEL_NAME" || -z "$MODEL_API_KEY" || ${#ORDER_API_TOKEN} -lt 16 || "$ORDER_API_TOKEN" = "$MODEL_API_KEY" ]]; then
        echo "请检查完整 HTTPS 地址、模型 ID、模型密钥和单独的网页口令。"; exit 1
    fi
    export MODEL_NAME MODEL_ENDPOINT MODEL_API_KEY ORDER_API_TOKEN
    export ORDER_CATALOG_DIR="${ORDER_CATALOG_DIR:-}"
    echo '页面只输入你自设的网页口令。在线模式不会默认载入示例商品目录。'
    ;;
*) echo '用法 bash start.command [demo|live]'; exit 2 ;;
esac
BASE="http://127.0.0.1:$PORT"
echo "启动地址 $BASE   停止请按 Ctrl+C"
if command -v curl >/dev/null && curl -s -o /dev/null --max-time 1 "$BASE/health" ; then
    echo "端口已被使用。可改用 PORT=8081 bash start.command $MODE"; exit 1
fi
if [[ "$(uname -s)" = Darwin && "${NO_OPEN:-}" != 1 ]]; then
    (for _ in {1..60}; do
        sleep 1
        if curl -fsS --max-time 1 "$BASE/health" 2>/dev/null | grep -q '"status":"UP"'; then open "$BASE/"; break; fi
    done) &
fi
exec "$JAVA" -Djava.awt.headless=true -jar "$JAR" --server.address=127.0.0.1 --server.port="$PORT" --orders.mode="$MODE"
