#!/bin/bash
# 一键启动（本地开发模式：构建后端 + 启动前端dev）
# 前置：JDK21+、Maven、Node18+、Docker（用 compose 起 PostgreSQL 16）
set -e
cd "$(dirname "$0")/.."
mkdir -p logs

echo "[1/4] 构建后端..."
mvn -q clean package -DskipTests

echo "[2/4] 准备数据库（docker compose postgres）..."
docker compose up -d postgres

echo "[3/4] 启动后端 :8080 ..."
PG_HOST=${PG_HOST:-127.0.0.1} PG_PORT=${PG_PORT:-5433} PG_DB=${PG_DB:-pcm} \
  PG_USER=${PG_USER:-pcm} PG_PASSWORD=${PG_PASSWORD:-pcm123456} \
  java -jar app/target/app-1.0.0-M1.jar >> logs/backend.log 2>&1 &
APP_PID=$!
sleep 8

echo "[4/4] 启动前端 :5173 ..."
cd web && npm install --no-fund --no-audit && npm run dev >> ../logs/frontend.log 2>&1 &
WEB_PID=$!

sleep 6
echo
echo "==== 启动完成 ===="
echo "前端:   http://localhost:5173"
echo "API:    http://localhost:8080/api/stats/overview"
echo "日志:   logs/backend.log / logs/frontend.log"
echo "演示数据: 新终端执行 sh scripts/demo-seed.sh"
echo "停止: kill $APP_PID $WEB_PID"
wait
