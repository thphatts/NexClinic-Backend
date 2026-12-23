package com.thphatts.clinicportal.modules.ai.service.agent;

import com.thphatts.clinicportal.config.security.UserPrincipal;
import com.thphatts.clinicportal.modules.ai.dto.AiAgentActionResult;
import com.thphatts.clinicportal.modules.appointment.dto.AppointmentRequest;
import com.thphatts.clinicportal.modules.appointment.dto.AppointmentResponse;
import com.thphatts.clinicportal.modules.appointment.entity.Appointment;
import com.thphatts.clinicportal.modules.appointment.entity.enums.AppointmentStatus;
import com.thphatts.clinicportal.modules.appointment.repository.AppointmentRepository;
import com.thphatts.clinicportal.modules.appointment.service.AppointmentService;
import com.thphatts.clinicportal.modules.doctor.entity.Doctor;
import com.thphatts.clinicportal.modules.doctor.repository.DoctorRepository;
import com.thphatts.clinicportal.modules.patient.entity.Patient;
import com.thphatts.clinicportal.modules.patient.repository.PatientRepository;
import com.thphatts.clinicportal.modules.user.entity.User;
import com.thphatts.clinicportal.modules.user.entity.enums.Role;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.thphatts.clinicportal.support.PersonFixtures.person;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AiToolRegistry Unit Tests")
class AiToolRegistryTest {

    private static final String PATIENT_USER_ID = "patient-user";
    private static final Long PATIENT_ID = 10L;
    private static final Long APPOINTMENT_ID = 42L;

    @Mock
    private AppointmentService appointmentService;

    @Mock
    private AppointmentRepository appointmentRepository;

    @Mock
    private DoctorRepository doctorRepository;

    @Mock
    private PatientRepository patientRepository;

    @Spy
    private Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Captor
    private ArgumentCaptor<AppointmentRequest> requestCaptor;

    @InjectMocks
    private AiToolRegistry registry;

    private UserPrincipal patientUser;
    private Patient patient;

    @BeforeEach
    void setUp() {
        patientUser = principal(PATIENT_USER_ID, Role.ROLE_PATIENT);
        patient = Patient.builder().id(PATIENT_ID).build();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @EnumSource(value = Role.class, names = "ROLE_PATIENT", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("Mọi vai trò ngoài bệnh nhân đều bị từ chối đặt và hủy lịch")
    void nonPatientRolesCannotCreateOrCancelAppointments(Role role) {
        UserPrincipal user = principal("user-" + role.name(), role);

        AiAgentActionResult createResult = registry.executeTool(
                "CREATE_APPOINTMENT", Map.of("doctorId", 20L), user);
        AiAgentActionResult cancelResult = registry.executeTool(
                "CANCEL_APPOINTMENT", Map.of("appointmentId", APPOINTMENT_ID), user);

        assertAll(
                () -> assertFalse(createResult.success()),
                () -> assertEquals("CREATE_APPOINTMENT", createResult.actionType()),
                () -> assertTrue(createResult.message().contains("tài khoản bệnh nhân")),
                () -> assertFalse(cancelResult.success()),
                () -> assertEquals("CANCEL_APPOINTMENT", cancelResult.actionType()),
                () -> assertTrue(cancelResult.message().contains("tài khoản bệnh nhân"))
        );
        verifyNoInteractions(patientRepository, appointmentRepository, doctorRepository, appointmentService);
    }

    @Test
    @DisplayName("Người dùng null bị từ chối trước khi truy cập repository")
    void nullUserIsRejectedBeforeRepositoryAccess() {
        AiAgentActionResult createResult = registry.executeTool(
                "CREATE_APPOINTMENT", Map.of("doctorId", 20L), null);
        AiAgentActionResult cancelResult = registry.executeTool(
                "CANCEL_APPOINTMENT", Map.of("appointmentId", APPOINTMENT_ID), null);

        assertAll(
                () -> assertFalse(createResult.success()),
                () -> assertEquals("CREATE_APPOINTMENT", createResult.actionType()),
                () -> assertTrue(createResult.message().contains("đăng nhập")),
                () -> assertFalse(cancelResult.success()),
                () -> assertEquals("CANCEL_APPOINTMENT", cancelResult.actionType()),
                () -> assertTrue(cancelResult.message().contains("đăng nhập"))
        );
        verifyNoInteractions(patientRepository, appointmentRepository, doctorRepository, appointmentService);
    }

    @Test
    @DisplayName("Lịch không tồn tại và lịch của bệnh nhân khác trả cùng thông báo")
    void missingAndForeignAppointmentsReturnTheSameMessage() {
        Appointment foreignAppointment = appointment(
                APPOINTMENT_ID, Patient.builder().id(99L).build(), AppointmentStatus.PENDING);
        when(patientRepository.findByUserId(PATIENT_USER_ID)).thenReturn(Optional.of(patient));
        when(appointmentRepository.findById(APPOINTMENT_ID))
                .thenReturn(Optional.empty(), Optional.of(foreignAppointment));

        AiAgentActionResult missingResult = registry.executeTool(
                "CANCEL_APPOINTMENT", Map.of("appointmentId", APPOINTMENT_ID), patientUser);
        AiAgentActionResult foreignResult = registry.executeTool(
                "CANCEL_APPOINTMENT", Map.of("appointmentId", APPOINTMENT_ID), patientUser);

        String expectedMessage = "Không tìm thấy lịch hẹn #42 của bạn.";
        assertAll(
                () -> assertFalse(missingResult.success()),
                () -> assertEquals("CANCEL_APPOINTMENT", missingResult.actionType()),
                () -> assertEquals(expectedMessage, missingResult.message()),
                () -> assertFalse(foreignResult.success()),
                () -> assertEquals("CANCEL_APPOINTMENT", foreignResult.actionType()),
                () -> assertEquals(expectedMessage, foreignResult.message()),
                () -> assertEquals(missingResult.message(), foreignResult.message())
        );
        verify(appointmentService, never()).cancelAppointment(any());
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @EnumSource(value = AppointmentStatus.class, names = {"CHECKED_IN", "COMPLETED", "CANCELLED"})
    @DisplayName("Lịch ở trạng thái không thể hủy được giữ nguyên")
    void nonCancellableAppointmentsRemainUnchanged(AppointmentStatus status) {
        Appointment existingAppointment = appointment(APPOINTMENT_ID, patient, status);
        when(patientRepository.findByUserId(PATIENT_USER_ID)).thenReturn(Optional.of(patient));
        when(appointmentRepository.findById(APPOINTMENT_ID)).thenReturn(Optional.of(existingAppointment));

        AiAgentActionResult result = registry.executeTool(
                "CANCEL_APPOINTMENT", Map.of("appointmentId", APPOINTMENT_ID), patientUser);

        assertAll(
                () -> assertFalse(result.success()),
                () -> assertEquals("CANCEL_APPOINTMENT", result.actionType()),
                () -> assertTrue(result.message().contains(status.name())),
                () -> assertEquals(status, existingAppointment.getStatus())
        );
        verify(appointmentService, never()).cancelAppointment(any());
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @EnumSource(value = AppointmentStatus.class, names = {"PENDING", "CONFIRMED"})
    @DisplayName("Bệnh nhân có thể hủy lịch PENDING hoặc CONFIRMED của chính mình")
    void cancellableOwnedAppointmentsCallService(AppointmentStatus status) {
        Appointment existingAppointment = appointment(APPOINTMENT_ID, patient, status);
        when(patientRepository.findByUserId(PATIENT_USER_ID)).thenReturn(Optional.of(patient));
        when(appointmentRepository.findById(APPOINTMENT_ID)).thenReturn(Optional.of(existingAppointment));

        AiAgentActionResult result = registry.executeTool(
                "CANCEL_APPOINTMENT", Map.of("appointmentId", APPOINTMENT_ID), patientUser);

        assertAll(
                () -> assertTrue(result.success()),
                () -> assertEquals("CANCEL_APPOINTMENT", result.actionType()),
                () -> assertEquals("CANCELLED", ((Map<?, ?>) result.resultData()).get("status"))
        );
        verify(appointmentService).cancelAppointment(APPOINTMENT_ID);
    }

    @Test
    @DisplayName("Đặt lịch dùng hồ sơ bệnh nhân của tài khoản và tạo lịch PENDING")
    void createAppointmentUsesCurrentPatientAndCallsService() {
        LocalDate appointmentDate = LocalDate.now().plusDays(1);
        AppointmentResponse response = pendingResponse(appointmentDate);
        when(patientRepository.findByUserId(PATIENT_USER_ID)).thenReturn(Optional.of(patient));
        when(appointmentService.createAppointment(any(AppointmentRequest.class))).thenReturn(response);

        AiAgentActionResult result = registry.executeTool("CREATE_APPOINTMENT", Map.of(
                "patientId", 999L,
                "doctorId", 20L,
                "appointmentDate", appointmentDate.toString(),
                "timeSlot", "09:00 - 10:00",
                "reason", "Tái khám"
        ), patientUser);

        verify(appointmentService).createAppointment(requestCaptor.capture());
        AppointmentRequest request = requestCaptor.getValue();
        assertAll(
                () -> assertTrue(result.success()),
                () -> assertEquals("CREATE_APPOINTMENT", result.actionType()),
                () -> assertSame(response, result.resultData()),
                () -> assertEquals(AppointmentStatus.PENDING,
                        ((AppointmentResponse) result.resultData()).status()),
                () -> assertEquals(PATIENT_ID, request.patientId()),
                () -> assertEquals(20L, request.doctorId()),
                () -> assertEquals(appointmentDate, request.appointmentDate()),
                () -> assertEquals("09:00 - 10:00", request.timeSlot()),
                () -> assertEquals("Tái khám", request.reason())
        );
        verify(patientRepository).findByUserId(PATIENT_USER_ID);
        verify(patientRepository, never()).findAll();
    }

    @Test
    @DisplayName("Ngày khám trong quá khứ trả lỗi validation và không gọi service")
    void pastAppointmentDateReturnsValidationFailure() {
        when(patientRepository.findByUserId(PATIENT_USER_ID)).thenReturn(Optional.of(patient));

        AiAgentActionResult result = registry.executeTool("CREATE_APPOINTMENT", Map.of(
                "doctorId", 20L,
                "appointmentDate", "2020-01-01",
                "timeSlot", "09:00 - 10:00"
        ), patientUser);

        assertAll(
                () -> assertFalse(result.success()),
                () -> assertEquals("CREATE_APPOINTMENT", result.actionType()),
                () -> assertEquals("Ngày khám phải là ngày hôm nay hoặc trong tương lai", result.message())
        );
        verify(appointmentService, never()).createAppointment(any());
    }

    @Test
    @DisplayName("SEARCH_DOCTOR vẫn trả danh sách bác sĩ khớp từ khóa")
    void searchDoctorReturnsMatchingDoctors() {
        Doctor matchingDoctor = Doctor.builder()
                .id(20L)
                .person(person("Bác sĩ An", null, null, null))
                .specialization("Tim mạch")
                .experienceYears(12)
                .build();
        Doctor otherDoctor = Doctor.builder()
                .id(21L)
                .person(person("Bác sĩ Bình", null, null, null))
                .specialization("Da liễu")
                .experienceYears(8)
                .build();
        when(doctorRepository.findAll()).thenReturn(List.of(matchingDoctor, otherDoctor));

        AiAgentActionResult result = registry.executeTool(
                "SEARCH_DOCTOR", Map.of("keyword", "Tim"), patientUser);

        assertInstanceOf(List.class, result.resultData());
        List<?> doctors = (List<?>) result.resultData();
        assertInstanceOf(Map.class, doctors.getFirst());
        Map<?, ?> doctor = (Map<?, ?>) doctors.getFirst();
        assertAll(
                () -> assertTrue(result.success()),
                () -> assertEquals("SEARCH_DOCTOR", result.actionType()),
                () -> assertEquals(1, doctors.size()),
                () -> assertEquals(20L, doctor.get("id")),
                () -> assertEquals("Bác sĩ An", doctor.get("fullName")),
                () -> assertEquals("Tim mạch", doctor.get("specialization")),
                () -> assertEquals(12, doctor.get("experienceYears"))
        );
        verify(doctorRepository).findAll();
        verifyNoInteractions(patientRepository, appointmentRepository, appointmentService);
    }

    private static UserPrincipal principal(String userId, Role role) {
        return new UserPrincipal(User.builder()
                .id(userId)
                .username(userId)
                .password("password")
                .role(role)
                .build());
    }

    private static Appointment appointment(Long id, Patient owner, AppointmentStatus status) {
        return Appointment.builder()
                .id(id)
                .patient(owner)
                .status(status)
                .build();
    }

    private static AppointmentResponse pendingResponse(LocalDate appointmentDate) {
        return new AppointmentResponse(
                100L,
                PATIENT_ID,
                "Bệnh nhân A",
                "0900000000",
                20L,
                "Bác sĩ An",
                "Tim mạch",
                BigDecimal.valueOf(300000),
                appointmentDate,
                "09:00 - 10:00",
                AppointmentStatus.PENDING,
                "Tái khám",
                "Tạo tự động bởi AI Agent Function Calling",
                LocalDateTime.now(),
                LocalDateTime.now()
        );
    }
}
