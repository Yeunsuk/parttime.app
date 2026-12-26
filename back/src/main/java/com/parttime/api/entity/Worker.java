package com.parttime.api.entity;

import jakarta.persistence.*;
import lombok.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

// 직원은 계정이 아니라 근무지에 딸린 이름일 뿐이다 (로그인, 아이디, 비밀번호 없음).
// 소속(WorkplaceMember)과 따로 두는 이유: 직원을 내보내도 근무기록과 이름은 남아야 하고,
// 같은 이름으로 다시 추가하면 옛 기록이 이어져야 한다. 그래서 (근무지, 이름)은 유일하다.
@Entity
@Table(name = "workers",
    uniqueConstraints = @UniqueConstraint(
        name = "uk_workers_workplace_name", columnNames = {"workplace_id", "name"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@EntityListeners(AuditingEntityListener.class)
public class Worker {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "workplace_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_workers_workplace"))
    private Workplace workplace;

    @Column(nullable = false)
    private String name;

    @CreatedDate
    private LocalDateTime createdAt;

    @Builder
    public Worker(Workplace workplace, String name) {
        this.workplace = workplace;
        this.name = name;
    }
}
