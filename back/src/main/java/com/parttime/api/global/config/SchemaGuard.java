package com.parttime.api.global.config;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// 직원 계정(users.role='WORKER')을 workers 테이블로 옮기는 이전(deploy/migrate-workers.sql)은
// ddl-auto: update가 해주지 못한다. 이전하지 않은 DB 위에서 뜨면 직원/근무기록 연결이 깨진 채
// 요청을 받게 되므로, 웹 서버가 열리기 전에 기동을 멈춘다. 이전 전의 백업을 복원한 경우에도
// 같은 이유로 걸린다.
@Component
@RequiredArgsConstructor
public class SchemaGuard implements SmartInitializingSingleton {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void afterSingletonsInstantiated() {
        Integer oldColumns = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM information_schema.columns "
                + "WHERE table_schema = current_schema AND table_name = 'users' AND column_name = 'role'",
            Integer.class);
        if (oldColumns != null && oldColumns > 0) {
            throw new IllegalStateException(
                "DB migration required: run migrate-workers.sql before starting this version (see DEPLOY.md)");
        }
    }
}
