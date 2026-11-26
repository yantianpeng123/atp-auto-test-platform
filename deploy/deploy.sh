#!/usr/bin/env bash
#
# 云端部署脚本（在 8.136.16.122 执行；由 Jenkins 通过 ssh 调用，也可手工跑）
#
# 设计前提：产物在测试环境构建一次并通过 SIT，这里只做「部署」，不重新编译。
#   - 产物按版本号存放：/opt/atp/releases/<版本>/
#   - 镜像按版本号构建：atp-backend:<版本> / atp-frontend:<版本>
#   - docker-compose 里引用的 :latest 只作为「当前指针」，部署即重新打 tag
#   - 回滚 = 把指针打回上一个版本 + 重建容器，不需要重新构建
#
# 用法：
#   bash deploy.sh --version 103
#   bash deploy.sh --version 103 --sha256 <jar的sha256>
#   bash deploy.sh --version 103 --frontend-only
#   bash deploy.sh --version 102 --rollback
#
# 产物上传位置（由流水线负责）：
#   /opt/atp/releases/103/atp-server.jar
#   /opt/atp/releases/103/frontend-dist/index.html ...

set -euo pipefail

APP_DIR="${APP_DIR:-/opt/atp}"
HEALTH_URL="http://127.0.0.1/api/auth/captcha"
HEALTH_TIMEOUT=150
KEEP_VERSIONS=3

VERSION=""
EXPECTED_JAR_SHA=""
FRONTEND_ONLY=0
DO_ROLLBACK=0
MIGRATIONS=()

while [ $# -gt 0 ]; do
  case "$1" in
    --version)       VERSION="${2:-}"; shift 2 ;;
    --sha256)        EXPECTED_JAR_SHA="${2:-}"; shift 2 ;;
    --frontend-only) FRONTEND_ONLY=1; shift ;;
    --rollback)      DO_ROLLBACK=1; shift ;;
    --keep)          KEEP_VERSIONS="${2:-3}"; shift 2 ;;
    -h|--help)       sed -n '3,19p' "$0"; exit 0 ;;
    *.sql)           MIGRATIONS+=("$1"); shift ;;
    *) echo "未知参数: $1"; exit 2 ;;
  esac
done

[ -n "$VERSION" ] || { echo "必须指定 --version"; exit 2; }

cd "$APP_DIR"
[ -f .env ] && { set -a; . ./.env; set +a; }
: "${MYSQL_ROOT_PASSWORD:?.env 缺少 MYSQL_ROOT_PASSWORD}"

TS="$(date '+%Y%m%d-%H%M%S')"
REL="$APP_DIR/releases/$VERSION"
log()  { echo "[$(date '+%H:%M:%S')] $*"; }
fail() { echo "[$(date '+%H:%M:%S')] 失败: $*" >&2; }

# compose 里固定引用 :latest，容器上记录的是「latest」而非版本号，
# 所以当前运行版本只能靠状态文件 maintain，不能从容器配置反推。
STATE_FILE="$APP_DIR/CURRENT_VERSION"

current_version() {
  if [ -f "$STATE_FILE" ]; then
    tr -d '[:space:]' < "$STATE_FILE"
  fi
}

set_current_version() {
  echo "$1" > "$STATE_FILE"
}

# ---------- 回滚模式：只切指针，不构建 ----------
if [ "$DO_ROLLBACK" -eq 1 ]; then
  docker image inspect "atp-backend:$VERSION" >/dev/null 2>&1 \
    || { fail "镜像 atp-backend:$VERSION 不存在，无法回滚。可用版本："; ls -1dt "$APP_DIR"/releases/*/ 2>/dev/null | head -5; exit 1; }
  log "回滚到版本 $VERSION"
  docker tag "atp-backend:$VERSION"  atp-backend:latest
  docker image inspect "atp-frontend:$VERSION" >/dev/null 2>&1 \
    && docker tag "atp-frontend:$VERSION" atp-frontend:latest \
    || log "前置镜像 atp-frontend:$VERSION 不存在，保留当前前端"
  docker compose stop backend frontend || true
  docker compose up -d backend frontend
  set_current_version "$VERSION"
  log "回滚完成，当前版本 $VERSION"
  exit 0
fi

# ---------- 0. 产物检查 ----------
if [ "$FRONTEND_ONLY" -eq 0 ]; then
  [ -f "$REL/atp-server.jar" ] || { fail "缺少 $REL/atp-server.jar，请先上传产物"; exit 1; }
fi
[ -f "$REL/frontend-dist/index.html" ] || { fail "缺少 $REL/frontend-dist/index.html，请先上传产物"; exit 1; }

# ---------- 1. 一致性校验（证明「跑的就是测过的那一份」） ----------
if [ -n "$EXPECTED_JAR_SHA" ] && [ "$FRONTEND_ONLY" -eq 0 ]; then
  ACTUAL="$(sha256sum "$REL/atp-server.jar" | awk '{print $1}')"
  if [ "$ACTUAL" != "$EXPECTED_JAR_SHA" ]; then
    fail "jar 校验不通过：期望 $EXPECTED_JAR_SHA，实际 $ACTUAL"
    exit 1
  fi
  log "jar 校验通过：$ACTUAL"
fi

# ---------- 2. 备份数据库 ----------
log "备份数据库 -> backup-$TS.sql"
docker exec atp-mysql mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" \
  --single-transaction --routines --triggers atp > "backup-$TS.sql"
ls -1t backup-*.sql 2>/dev/null | tail -n +6 | xargs -r rm -f

# ---------- 3. 数据库迁移（必须与测试环境一致） ----------
for m in "${MIGRATIONS[@]:-}"; do
  [ -n "$m" ] || continue
  [ -f "$m" ] || { fail "迁移文件不存在: $m"; exit 1; }
  log "执行迁移 $m"
  docker exec -i atp-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" atp < "$m"
done

# ---------- 4. 构建镜像（只是把 jar 装进镜像，不编译） ----------
PREV_VERSION="$(current_version)"
log "当前版本: ${PREV_VERSION:-无}  目标版本: $VERSION"

mkdir -p "$REL" deploy-assets
if [ ! -f deploy-assets/Dockerfile.backend ]; then
  cat > deploy-assets/Dockerfile.backend <<'EOF'
FROM eclipse-temurin:17-jdk-jammy
WORKDIR /app
COPY atp-server.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java","-jar","app.jar"]
EOF
fi
if [ ! -f deploy-assets/Dockerfile.frontend ]; then
  cat > deploy-assets/Dockerfile.frontend <<'EOF'
FROM nginx:1.27-alpine
RUN rm -f /etc/nginx/conf.d/default.conf
ENV BACKEND_HOST=backend
ENV BACKEND_PORT=8081
COPY nginx.conf /etc/nginx/templates/default.conf.template
COPY frontend-dist /usr/share/nginx/html
EXPOSE 80
EOF
fi

cp -f frontend/nginx.conf "$REL/nginx.conf"

if [ "$FRONTEND_ONLY" -eq 0 ]; then
  log "构建后端镜像 atp-backend:$VERSION"
  docker build -q -f deploy-assets/Dockerfile.backend -t "atp-backend:$VERSION" "$REL"
fi
log "构建前端镜像 atp-frontend:$VERSION"
docker build -q -f deploy-assets/Dockerfile.frontend -t "atp-frontend:$VERSION" "$REL"

# ---------- 5. 切换指针并重建容器（先停后起，避免两份 JVM 共存） ----------
do_rollback() {
  if [ -n "$PREV_VERSION" ] && docker image inspect "atp-backend:$PREV_VERSION" >/dev/null 2>&1; then
    fail "自动回滚到上一个版本 $PREV_VERSION"
    docker tag "atp-backend:$PREV_VERSION"  atp-backend:latest
    docker tag "atp-frontend:$PREV_VERSION" atp-frontend:latest
    docker compose stop backend frontend || true
    docker compose up -d backend frontend || true
    set_current_version "$PREV_VERSION"
  else
    fail "没有可用的上一个版本（状态文件 $STATE_FILE 无记录或镜像已清理），容器停留在当前状态"
  fi
  fail "数据库备份：$APP_DIR/backup-$TS.sql"
  exit 1
}

docker tag "atp-backend:$VERSION"  atp-backend:latest
docker tag "atp-frontend:$VERSION" atp-frontend:latest

if [ "$FRONTEND_ONLY" -eq 1 ]; then
  log "只重建前端容器"
  docker compose up -d --force-recreate frontend
else
  log "重建后端与前端容器"
  docker compose stop backend frontend || true
  docker compose up -d backend frontend
fi

# ---------- 6. 健康检查 ----------
log "健康检查（最多 ${HEALTH_TIMEOUT}s）：$HEALTH_URL"
deadline=$(( $(date +%s) + HEALTH_TIMEOUT ))
code="000"
while [ "$(date +%s)" -lt "$deadline" ]; do
  code="$(curl -s -o /dev/null -w '%{http_code}' "$HEALTH_URL" || true)"
  [ "$code" = "200" ] && break
  sleep 3
done

if [ "$code" != "200" ]; then
  fail "健康检查超时（最后返回码 $code），后端日志："
  docker logs --tail 40 atp-backend 2>&1 || true
  do_rollback
fi

set_current_version "$VERSION"
log "部署成功，版本 $VERSION"
docker ps --filter name=atp --format 'table {{.Names}}\t{{.Status}}\t{{.Ports}}'

# ---------- 7. 清理旧版本（保留最近 N 个） ----------
log "清理旧版本，保留最近 $KEEP_VERSIONS 个"
ls -1dt releases/*/ 2>/dev/null | tail -n +$((KEEP_VERSIONS + 1)) | while read -r d; do
  v="$(basename "$d")"
  [ "$v" = "$VERSION" ] && continue
  rm -rf "$d"
  docker rmi "atp-backend:$v" "atp-frontend:$v" >/dev/null 2>&1 || true
  log "已清理版本 $v"
done
