package com.weiver.applicant.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.Award;
import com.weiver.applicant.dto.request.post.AwardRequestDTO;
import com.weiver.applicant.dto.request.put.AwardUpdateDetailDTO;
import com.weiver.applicant.dto.request.put.AwardUpdateRequestDTO;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.repository.AwardRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Transactional
@RequiredArgsConstructor
public class AwardService {
    private final AwardRepository awardRepository;
    private final ApplicantRepository applicantRepository;
    private final ResumeService resumeService;

    public void saveAwardInfo(String publicId, AwardRequestDTO requestDTO) {
        // 기존 경로는 마스터 이력서에 쓴다(없으면 지연 생성).
        Resume master = resumeService.getOrCreateMaster(getApplicant(publicId));

        List<Award> awardList = requestDTO.toEntityList(master);

        awardRepository.saveAll(awardList);
        if (!awardList.isEmpty()) {
            master.markAwardAdded();
        }
    }


    public void updateAwardInfo(String publicId, AwardUpdateRequestDTO requestDTO) {
        // 목록·삭제 범위·소유 확인을 마스터 이력서 항목으로 좁힌다. 공고별 이력서 항목 ID는 NOT_FOUND다.
        Resume master = resumeService.getOrCreateMaster(getApplicant(publicId));

        List<Award> existingAwards = awardRepository.findAllByResumeOrderByAwardIdAsc(master);

        // DTO 에서 수정 대상만 추출
        Set<Long> requestAwardIds = requestDTO.awardList().stream()
                .map(AwardUpdateDetailDTO::awardId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        // 삭제 할 데이터
        List<Award> toDelete = existingAwards.stream()
                .filter(award -> !requestAwardIds.contains(award.getAwardId()))
                .toList();
        awardRepository.deleteAll(toDelete);
        if (!requestDTO.awardList().isEmpty()) {
            master.markAwardAdded();
        }

        List<Award> toSave = new ArrayList<>();
        for(AwardUpdateDetailDTO detailDTO : requestDTO.awardList()) {
            if(detailDTO.awardId() == null) {
                toSave.add(detailDTO.toEntity(master));
            } else {
                Award existingAward = existingAwards.stream()
                        .filter(award -> award.getAwardId().equals(detailDTO.awardId()))
                        .findFirst()
                        .orElseThrow(() -> new BusinessException(ErrorCode.AWARD_NOT_FOUND));

                if(!existingAward.getApplicant().getPublicId().equals(publicId)) {
                    throw new BusinessException(ErrorCode.FORBIDDEN);
                }

                existingAward.updateAward(detailDTO);
            }
        }

        if (!toSave.isEmpty()) {
            awardRepository.saveAll(toSave);
        }
    }



    private Applicant getApplicant(String publicId) {
        Applicant applicant = applicantRepository.findByPublicId(publicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.APPLICANT_NOT_FOUND));
        return applicant;
    }


}
