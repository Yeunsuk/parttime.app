package com.parttime.api.domain.workplace.service;

import com.parttime.api.domain.auth.repository.UserRepository;
import com.parttime.api.domain.workplace.dto.AddMemberRequest;
import com.parttime.api.domain.workplace.dto.WorkerResponse;
import com.parttime.api.domain.workplace.repository.WorkerRepository;
import com.parttime.api.domain.workplace.repository.WorkplaceMemberRepository;
import com.parttime.api.domain.workplace.repository.WorkplaceRepository;
import com.parttime.api.entity.User;
import com.parttime.api.entity.Worker;
import com.parttime.api.entity.Workplace;
import com.parttime.api.entity.WorkplaceMember;
import com.parttime.api.global.exception.BusinessException;
import com.parttime.api.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 직원 추가 규칙: 직원은 근무지 안의 이름이고, 같은 이름은 같은 사람이다.
class WorkplaceServiceAddMemberTest {

    private WorkplaceMemberRepository memberRepository;
    private WorkerRepository workerRepository;
    private WorkplaceService service;
    private Workplace workplace;

    @BeforeEach
    void setUp() {
        WorkplaceRepository workplaceRepository = mock(WorkplaceRepository.class);
        memberRepository = mock(WorkplaceMemberRepository.class);
        workerRepository = mock(WorkerRepository.class);
        service = new WorkplaceService(workplaceRepository, memberRepository,
            mock(UserRepository.class), workerRepository);

        User owner = User.builder().email("owner").password("hash").name("사장").build();
        ReflectionTestUtils.setField(owner, "id", 1L);
        workplace = Workplace.builder().owner(owner).name("가게").hourlyWage(10000).build();
        ReflectionTestUtils.setField(workplace, "id", 10L);
        when(workplaceRepository.findById(10L)).thenReturn(Optional.of(workplace));
        when(workerRepository.save(any(Worker.class))).thenAnswer(inv -> {
            Worker saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 100L);
            return saved;
        });
    }

    private AddMemberRequest request(String name) {
        AddMemberRequest req = mock(AddMemberRequest.class);
        when(req.getName()).thenReturn(name);
        return req;
    }

    private Worker existingWorker() {
        Worker worker = Worker.builder().workplace(workplace).name("민수").build();
        ReflectionTestUtils.setField(worker, "id", 7L);
        when(workerRepository.findByWorkplaceIdAndName(10L, "민수")).thenReturn(Optional.of(worker));
        return worker;
    }

    @Test
    void 처음_보는_이름이면_직원을_만들어_소속시킨다() {
        WorkerResponse res = service.addMember(1L, 10L, request("  민수 "));

        assertThat(res.getId()).isEqualTo(100L);
        assertThat(res.getName()).isEqualTo("민수");
        verify(memberRepository).save(any(WorkplaceMember.class));
    }

    @Test
    void 내보냈던_이름을_다시_추가하면_같은_직원으로_이어진다() {
        existingWorker();

        WorkerResponse res = service.addMember(1L, 10L, request("민수"));

        assertThat(res.getId()).isEqualTo(7L);
        verify(workerRepository, never()).save(any(Worker.class));
        verify(memberRepository).save(any(WorkplaceMember.class));
    }

    @Test
    void 이미_소속된_직원은_인원이_가득_차도_그대로_돌려준다() {
        Worker worker = existingWorker();
        when(memberRepository.findByWorkplaceIdAndWorkerId(10L, 7L)).thenReturn(Optional.of(
            WorkplaceMember.builder().workplace(workplace).worker(worker).build()));
        when(memberRepository.countByWorkplaceId(10L)).thenReturn(7L);

        assertThat(service.addMember(1L, 10L, request("민수")).getId()).isEqualTo(7L);
        verify(memberRepository, never()).save(any(WorkplaceMember.class));
    }

    @Test
    void 인원이_가득_차면_직원을_만들지_않고_거부한다() {
        when(memberRepository.countByWorkplaceId(10L)).thenReturn(7L);

        assertThatThrownBy(() -> service.addMember(1L, 10L, request("민수")))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.WORKPLACE_MEMBER_LIMIT_EXCEEDED));
        verify(workerRepository, never()).save(any(Worker.class));
    }

    @Test
    void 남의_근무지에는_추가할_수_없다() {
        assertThatThrownBy(() -> service.addMember(2L, 10L, request("민수")))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ACCESS_DENIED));
        verify(workerRepository, never()).save(any(Worker.class));
    }
}
