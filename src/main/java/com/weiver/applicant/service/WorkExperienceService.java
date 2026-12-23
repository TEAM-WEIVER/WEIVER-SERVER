package com.weiver.applicant.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.applicant.domain.Resume;
import com.weiver.applicant.domain.WorkExperience;
import com.weiver.applicant.dto.request.post.WorkExperienceRequestDTO;
import com.weiver.applicant.dto.request.put.WorkExperienceUpdateDetailDTO;
import com.weiver.applicant.dto.request.put.WorkExperienceUpdateRequestDTO;
import com.weiver.applicant.repository.ApplicantRepository;
import com.weiver.applicant.repository.WorkExperienceRepository;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.matching.dto.response.MajorCareerDTO;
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
public class WorkExperienceService {

    private final WorkExperienceRepository workExperienceRepository;
    private final ApplicantRepository applicantRepository;
    private final ResumeService resumeService;


    public void saveWorkExperienceInfo(String publicId, WorkExperienceRequestDTO requestDTO) {
        // 기존 경로는 마스터 이력서에 쓴다(없으면 지연 생성).
        Resume master = resumeService.getOrCreateMaster(getApplicant(publicId));

        List<WorkExperience> experienceList = requestDTO.toEntityList(master);

        workExperienceRepository.saveAll(experienceList);
        if (!experienceList.isEmpty()) {
            master.markCareerAdded();
        }
    }

    public void updateWorkExperienceInfo(String publicId, WorkExperienceUpdateRequestDTO requestDTO) {
        // 목록·삭제 범위·소유 확인을 마스터 이력서 항목으로 좁힌다. 공고별 이력서 항목 ID는 NOT_FOUND다.
        Resume master = resumeService.getOrCreateMaster(getApplicant(publicId));

        List<WorkExperience> existingExperiences = workExperienceRepository.findAllByResumeOrderByStartDateDesc(master);

        Set<Long> requestExperienceIds = requestDTO.workExperienceList().stream()
                .map(WorkExperienceUpdateDetailDTO::workExperienceId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        List<WorkExperience> toDelete = existingExperiences.stream()
                .filter(we -> !requestExperienceIds.contains(we.getExperienceId()))
                .toList();
        workExperienceRepository.deleteAll(toDelete);
        if (!requestDTO.workExperienceList().isEmpty()) {
            master.markCareerAdded();
        }

        List<WorkExperience> toSave = new ArrayList<>();
        for(WorkExperienceUpdateDetailDTO detailDTO : requestDTO.workExperienceList()) {
            if(detailDTO.workExperienceId() == null) {
                toSave.add(detailDTO.toEntity(master));
            } else {
                WorkExperience existingExperience = existingExperiences.stream()
                        .filter(we -> we.getExperienceId().equals(detailDTO.workExperienceId()))
                        .findFirst()
                        .orElseThrow(() -> new BusinessException(ErrorCode.EXPERIENCE_NOT_FOUND));

                if(!existingExperience.getApplicant().getPublicId().equals(publicId)) {
                    throw new BusinessException(ErrorCode.FORBIDDEN);
                }

                existingExperience.updateWorkExperience(detailDTO);
            }
        }

        if (!toSave.isEmpty()) {
            workExperienceRepository.saveAll(toSave);
        }

    }

    /**
     * 직급 불러오기
     * */
    public String getPositionName(String applicantPublicId) {
        Applicant applicant = getApplicant(applicantPublicId);

        List<WorkExperience> experiences = workExperienceRepository.findAllInMasterByApplicantOrderByStartDateDesc(applicant);
        if(experiences.isEmpty()) {
            return null;
        }
        return experiences.get(0).getPosition();
    }

    /**
     * 경력 요약 조회
     * */
    public List<MajorCareerDTO> getCareerSummary(String applicantPublicId) {
        Applicant applicant = getApplicant(applicantPublicId);

        List<WorkExperience> experiences = workExperienceRepository.findAllInMasterByApplicantOrderByStartDateDesc(applicant);
        return experiences.stream()
                .map(MajorCareerDTO::from)
                .toList();
    }

    private Applicant getApplicant(String publicId) {
        Applicant applicant = applicantRepository.findByPublicId(publicId)
                .orElseThrow(() -> new BusinessException(ErrorCode.APPLICANT_NOT_FOUND));
        return applicant;
    }
}
