package com.weiver.matching.service;

import com.weiver.applicant.domain.Applicant;
import com.weiver.global.email.dto.EmailSendRequest;
import com.weiver.global.email.service.EmailSender;
import com.weiver.global.exception.BusinessException;
import com.weiver.global.exception.ErrorCode;
import com.weiver.jobposting.domain.EmailTemplate;
import com.weiver.jobposting.repository.EmailTemplateRepository;
import com.weiver.jobposting.repository.JobPostingRepository;
import com.weiver.matching.domain.MatchResult;
import com.weiver.matching.dto.request.ApplicantSearchCondition;
import com.weiver.matching.dto.response.ApplicantListPageResponseDTO;
import com.weiver.matching.repository.MatchResultRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class MatchResultServiceTest {

    @InjectMocks
    private MatchResultService matchResultService;

    @Mock
    private MatchResultRepository matchResultRepository;

    @Mock
    private EmailTemplateRepository emailTemplateRepository;

    @Mock
    private EmailSender emailSender;

    @Mock
    private JobPostingRepository jobPostingRepository;

    @Test
    @DisplayName("성공: 템플릿의 {{name}} 치환 변수가 지원자 이름으로 정상 치환되어 메일이 발송된다.")
    void sendContactEmail_Success_WithTemplateReplacement() {
        // given
        Long jdId = 1L;
        String applicantPublicId = "app-123";
        String companyPublicId = "comp-456";

        Applicant applicant = Applicant.builder()
                .name("이현우")
                .email("lee@example.com")
                .build();

        MatchResult matchResult = MatchResult.builder()
                .applicant(applicant)
                .build();

        EmailTemplate template = EmailTemplate.builder()
                .emailTitle("서류 합격을 축하합니다.")
                .emailContent("안녕하세요 {{name}}님, 위버(Weiver)입니다.")
                .build();

        given(matchResultRepository.findMatchResultForContact(
                jdId, applicantPublicId, companyPublicId))
                .willReturn(Optional.of(matchResult));

        given(emailTemplateRepository.findWithJobPostingByJdId(jdId))
                .willReturn(Optional.of(template));

        // when
        matchResultService.sendContactEmail(jdId, applicantPublicId, companyPublicId);

        // then
        ArgumentCaptor<EmailSendRequest> requestCaptor = ArgumentCaptor.forClass(EmailSendRequest.class);
        verify(emailSender).send(requestCaptor.capture());

        EmailSendRequest sentRequest = requestCaptor.getValue();
        assertThat(sentRequest.to()).isEqualTo("lee@example.com");
        assertThat(sentRequest.subject()).isEqualTo("서류 합격을 축하합니다.");
        assertThat(sentRequest.htmlContent()).isEqualTo("안녕하세요 이현우님, 위버(Weiver)입니다.");
    }

    @Test
    @DisplayName("성공 엣지케이스: 템플릿 본문에 {{name}} 변수가 없어도 정상적으로 발송된다.")
    void sendContactEmail_Success_WithoutReplacement() {
        // given
        Long jdId = 1L;
        Applicant applicant = Applicant.builder().name("이현우").email("lee@example.com").build();
        MatchResult matchResult = MatchResult.builder().applicant(applicant).build();

        EmailTemplate template = EmailTemplate.builder()
                .emailTitle("안내 메일")
                .emailContent("안녕하세요. 서류 합격자 대상 안내입니다.")
                .build();

        given(matchResultRepository.findMatchResultForContact(any(), any(), any()))
                .willReturn(Optional.of(matchResult));
        given(emailTemplateRepository.findWithJobPostingByJdId(any()))
                .willReturn(Optional.of(template));

        // when
        matchResultService.sendContactEmail(jdId, "app-123", "comp-456");

        // then
        ArgumentCaptor<EmailSendRequest> requestCaptor = ArgumentCaptor.forClass(EmailSendRequest.class);
        verify(emailSender).send(requestCaptor.capture());

        assertThat(requestCaptor.getValue().htmlContent()).isEqualTo("안녕하세요. 서류 합격자 대상 안내입니다.");
    }

    @Test
    @DisplayName("엣지케이스: 템플릿 본문이나 지원자 이름이 null이어도 NPE 발생 없이 발송 파라미터가 만들어진다.")
    void sendContactEmail_Success_WhenBodyOrNameIsNull() {
        // given
        Long jdId = 1L;
        Applicant applicant = Applicant.builder().name(null).email("lee@example.com").build();
        MatchResult matchResult = MatchResult.builder().applicant(applicant).build();

        EmailTemplate template = EmailTemplate.builder()
                .emailTitle("제목만 있는 메일")
                .emailContent(null)
                .build();

        given(matchResultRepository.findMatchResultForContact(any(), any(), any()))
                .willReturn(Optional.of(matchResult));
        given(emailTemplateRepository.findWithJobPostingByJdId(any()))
                .willReturn(Optional.of(template));

        // when
        matchResultService.sendContactEmail(jdId, "app-123", "comp-456");

        // then
        ArgumentCaptor<EmailSendRequest> requestCaptor = ArgumentCaptor.forClass(EmailSendRequest.class);
        verify(emailSender).send(requestCaptor.capture());

        assertThat(requestCaptor.getValue().htmlContent()).isNull();
    }

    @Test
    @DisplayName("실패: 지원자의 이메일 주소가 없거나 비어있으면 EMAIL_NOT_FOUND 예외가 발생한다.")
    void sendContactEmail_ThrowsEmailNotFound_WhenEmailIsBlank() {
        // given
        Long jdId = 1L;
        // 이메일이 없는 구직자 세팅
        Applicant applicant = Applicant.builder().name("이현우").email("").build();
        MatchResult matchResult = MatchResult.builder().applicant(applicant).build();
        EmailTemplate template = EmailTemplate.builder().build();

        given(matchResultRepository.findMatchResultForContact(any(), any(), any()))
                .willReturn(Optional.of(matchResult));
        given(emailTemplateRepository.findWithJobPostingByJdId(any()))
                .willReturn(Optional.of(template));

        // when & then
        assertThatThrownBy(() -> matchResultService.sendContactEmail(jdId, "app-123", "comp-456"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("수신자 이메일이 존재하지 않습니다.");
    }

    @Test
    @DisplayName("실패: 해당 기업의 공고에 매칭된 이력이 없으면 FORBIDDEN 예외가 발생한다.")
    void sendContactEmail_ThrowsForbidden_WhenMatchResultNotFound() {
        // given
        Long jdId = 1L;
        String applicantPublicId = "app-123";
        String companyPublicId = "comp-456";

        given(matchResultRepository.findMatchResultForContact(
                jdId, applicantPublicId, companyPublicId))
                .willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> matchResultService.sendContactEmail(jdId, applicantPublicId, companyPublicId))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.FORBIDDEN.defaultMessage);
    }

    @Test
    @DisplayName("실패: 공고에 등록된 이메일 템플릿이 없으면 EMAIL_NOT_FOUND 예외가 발생한다.")
    void sendContactEmail_ThrowsEmailNotFound_WhenTemplateNotFound() {
        // given
        Long jdId = 1L;
        String applicantPublicId = "app-123";
        String companyPublicId = "comp-456";

        MatchResult matchResult = MatchResult.builder().build();

        given(matchResultRepository.findMatchResultForContact(
                jdId, applicantPublicId, companyPublicId))
                .willReturn(Optional.of(matchResult));

        given(emailTemplateRepository.findWithJobPostingByJdId(jdId))
                .willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> matchResultService.sendContactEmail(jdId, applicantPublicId, companyPublicId))
                .isInstanceOf(BusinessException.class)
                .hasMessage(ErrorCode.EMAIL_NOT_FOUND.defaultMessage);
    }

    @Test
    @DisplayName("성공: size가 상한(100)이면 소유 공고 확인 후 같은 page·size로 목록을 조회한다.")
    void searchApplicantList_Success_WithMaxSize() {
        // given
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder().jdId(1L).build();
        given(jobPostingRepository.existsByJdIdAndCompany_PublicId(1L, "comp-456")).willReturn(true);
        given(matchResultRepository.searchApplicants(any(ApplicantSearchCondition.class), any(Pageable.class)))
                .willReturn(Page.empty(PageRequest.of(2, 100)));

        // when
        ApplicantListPageResponseDTO response = matchResultService.searchApplicantList(condition, 2, 100, "comp-456");

        // then
        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(matchResultRepository).searchApplicants(eq(condition), pageableCaptor.capture());
        assertThat(pageableCaptor.getValue()).isEqualTo(PageRequest.of(2, 100));
        assertThat(response.content()).isEmpty();
    }

    @Test
    @DisplayName("성공: 기술 스택 검색어는 별칭을 표준명으로 바꾸고 공백을 지운 뒤 리포지토리에 넘긴다.")
    void searchApplicantList_NormalizesTechStacks() {
        // given
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder()
                .jdId(1L)
                .keyword("홍길동")
                .techStacks(List.of(" 스프링부트 ", "react", " "))
                .build();
        given(jobPostingRepository.existsByJdIdAndCompany_PublicId(1L, "comp-456")).willReturn(true);
        given(matchResultRepository.searchApplicants(any(ApplicantSearchCondition.class), any(Pageable.class)))
                .willReturn(Page.empty(PageRequest.of(0, 10)));

        // when
        matchResultService.searchApplicantList(condition, 0, 10, "comp-456");

        // then
        ArgumentCaptor<ApplicantSearchCondition> conditionCaptor = ArgumentCaptor.forClass(ApplicantSearchCondition.class);
        verify(matchResultRepository).searchApplicants(conditionCaptor.capture(), any(Pageable.class));
        ApplicantSearchCondition captured = conditionCaptor.getValue();
        assertThat(captured.techStacks()).containsExactly("Spring Boot", "react");
        assertThat(captured.jdId()).isEqualTo(1L);
        assertThat(captured.keyword()).isEqualTo("홍길동");
    }

    @Test
    @DisplayName("실패: page가 음수면 BAD_REQUEST 예외가 발생하고 공고·목록을 조회하지 않는다.")
    void searchApplicantList_ThrowsBadRequest_WhenPageIsNegative() {
        // given
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder().jdId(1L).build();

        // when & then
        assertThatThrownBy(() -> matchResultService.searchApplicantList(condition, -1, 10, "comp-456"))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        verifyNoInteractions(jobPostingRepository, matchResultRepository);
    }

    @Test
    @DisplayName("실패: size가 1 미만이거나 100을 초과하면 BAD_REQUEST 예외가 발생하고 공고·목록을 조회하지 않는다.")
    void searchApplicantList_ThrowsBadRequest_WhenSizeIsOutOfRange() {
        // given
        ApplicantSearchCondition condition = ApplicantSearchCondition.builder().jdId(1L).build();

        // when & then
        assertThatThrownBy(() -> matchResultService.searchApplicantList(condition, 0, 0, "comp-456"))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> matchResultService.searchApplicantList(condition, 0, 101, "comp-456"))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        verifyNoInteractions(jobPostingRepository, matchResultRepository);
    }
}