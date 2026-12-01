package com.weiver.notification.repository;

import com.weiver.notification.domain.Notification;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long> {
    // 공고별 "새로운 지원자 수" = 읽지 않은 알림에 담긴 새 매칭 건수의 합.
    // 알림은 배치마다 공고별로 1건만 만들어지므로 알림 건수가 아니라 matchCount를 합산한다.
    @Query("SELECT n.jdId, SUM(n.matchCount) " +
            "FROM Notification n " +
            "WHERE n.jdId IN :jdIds AND n.isRead = false " +
            "GROUP BY n.jdId")
    List<Object[]> countNewApplicantsByJdIds(@Param("jdIds") List<Long> jdIds);

    @Query("""
        SELECT n
        FROM Notification n
        WHERE n.company.companyId = (
            SELECT c.companyId
            FROM Company c
            WHERE c.publicId = :companyPublicId
        )
        ORDER BY n.createTime DESC, n.notificationId DESC
        """)
    Slice<Notification> findSliceByCompanyPublicId(
            @Param("companyPublicId") String companyPublicId,
            Pageable pageable
    );

    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE Notification n SET n.isRead = true
            WHERE n.company.companyId = (
                SELECT c.companyId FROM Company c WHERE c.publicId = :companyPublicId
            ) AND n.isRead = false
            """)
    int markAllAsReadByCompanyPublicId(@Param("companyPublicId") String companyPublicId);
}
