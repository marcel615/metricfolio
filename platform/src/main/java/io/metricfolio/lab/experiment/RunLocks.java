package io.metricfolio.lab.experiment;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 실행별 배타 작업(수집·검증 시작·삭제·초기화) 직렬화. 같은 실행에 동시에 요청이 오면 기다리지 않고 거절해
 * 삭제·초기화 중에 수집이나 검증이 시작되는 충돌을 막는다.
 */
@Component
public class RunLocks {

    private final Set<Long> busy = ConcurrentHashMap.newKeySet();

    public <T> T exclusive(long runId, Supplier<T> action) {
        if (!busy.add(runId)) {
            throw new IllegalStateException("이 실행에서 다른 작업이 진행 중입니다. 끝난 뒤 다시 시도하세요.");
        }
        try {
            return action.get();
        } finally {
            busy.remove(runId);
        }
    }

    public void exclusive(long runId, Runnable action) {
        exclusive(runId, () -> {
            action.run();
            return null;
        });
    }
}
