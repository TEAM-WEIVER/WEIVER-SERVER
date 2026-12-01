package com.weiver.notification.domain;

import com.weiver.company.domain.Company;
import com.weiver.global.common.BaseTimeEntity;
import com.weiver.notification.type.NotificationType;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.ColumnDefault;

@Entity
@Getter
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
        name = "notifications",
        indexes = @Index(
                name = "idx_notifications_company_created_id",
                columnList = "company_id, create_time DESC, notification_id DESC"
        )
)
public class Notification extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "notification_id")
    private Long notificationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false)
    private NotificationType type;

    @Column(name = "message", nullable = false)
    private String message;

    @Builder.Default
    @Column(name = "is_read", nullable = false)
    private Boolean isRead = false;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "company_id", nullable = false)
    private Company company;

    // 알림 생성 당시의 식별자 스냅샷. 매칭 결과 교체 후에도 알림을 보존한다.
    @Column(name = "match_id", nullable = false)
    private Long matchId;

    @Column(name = "jd_id", nullable = false)
    private Long jdId;

    // 이 알림이 묶은 새 매칭 건수. 공고별 "새로운 지원자 수"는 읽지 않은 알림의 이 값을 합산한다.
    // 운영 컬럼은 docs/sql/notification-225-match-count.sql로 기본값 1과 함께 추가한다(이전 알림은 1건으로 본다).
    @Builder.Default
    @ColumnDefault("1")
    @Column(name = "match_count", nullable = false)
    private Integer matchCount = 1;

    public void markAsRead() {
        this.isRead = true;
    }
}
