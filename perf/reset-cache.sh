#!/bin/bash
# 브리핑·섹터 캐시와 락을 지워 "첫 조회" 상태로 만든다. 로그인 토큰(refresh:*)은 건드리지 않는다.
set -e
for pattern in 'briefing:*' 'sector-analysis:*'; do
  docker exec toosung-redis sh -c "redis-cli --scan --pattern '$pattern' | xargs -r redis-cli del" > /dev/null
done
echo "남은 키:"
docker exec toosung-redis sh -c "redis-cli --scan --pattern 'briefing:*'; redis-cli --scan --pattern 'sector-analysis:*'"
echo "(위에 아무것도 없으면 정상)"