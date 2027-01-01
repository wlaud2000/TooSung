package com.project.toosung_back.global;

import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Hibernate가 커넥션을 언제 잡고 언제 놓는지(커넥션 처리 모드)를 실제 앱 설정에서 확인한다.
 * OSIV 노트의 근거용. 확인이 끝나면 지워도 된다.
 */
@SpringBootTest
@ActiveProfiles("test")
class ConnectionHandlingModeTest {

    @Autowired private EntityManagerFactory emf;

    @Test
    @DisplayName("Hibernate 커넥션 처리 모드 출력")
    void print_connection_handling_mode() {
        Object mode = emf.getProperties().get("hibernate.connection.handling_mode");
        System.out.println();
        System.out.println("===== Hibernate 커넥션 처리 모드 =====");
        System.out.println("  hibernate.connection.handling_mode : " + mode);
        System.out.println("=".repeat(40));
    }
}