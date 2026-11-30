package com.weiver.interview.service;

import com.weiver.applicant.repository.ApplicantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ApplicantVoiceTaskGuard {
    private final ApplicantRepository applicants;

    /** 탈퇴와 질문 음성 생성이 동시에 실행되어 파기된 파일이 다시 업로드되는 것을 막는다. */
    @Transactional
    public void runForExistingApplicant(String publicId, Runnable task) {
        if (applicants.findByPublicIdAndDeletedFalseForUpdate(publicId).isPresent()) {
            task.run();
        }
    }
}
