package com.bms.processing.service;

import com.bms.processing.entity.AuditEventEntity;
import com.bms.processing.repository.AuditEventRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AuditActorTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private String recordedActor(String requested) {
        AuditEventRepository repository = mock(AuditEventRepository.class);
        new AuditEventService(repository).logEvent(1L, "TEST", "m", null, null, requested, false);

        ArgumentCaptor<AuditEventEntity> captor = ArgumentCaptor.forClass(AuditEventEntity.class);
        verify(repository).save(captor.capture());
        return captor.getValue().getCreatedBy();
    }

    @Test
    void genericSystemActorIsReplacedByTheSignedInUser() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("jane.doe", "n/a", "ROLE_USER"));

        assertEquals("jane.doe", recordedActor("SYSTEM"));
        assertEquals("jane.doe", recordedActor("system"));
        assertEquals("jane.doe", recordedActor(null));
    }

    @Test
    void anExplicitActorIsNeverOverridden() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("jane.doe", "n/a", "ROLE_USER"));

        assertEquals("share:7", recordedActor("share:7"));
        assertEquals("other.admin", recordedActor("other.admin"));
    }

    @Test
    void backgroundWorkStaysSystem() {
        assertEquals("SYSTEM", recordedActor("SYSTEM"));
        assertEquals("SYSTEM", recordedActor(null));
    }

    @Test
    void anonymousCallersAreNotRecordedAsPeople() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        assertEquals("SYSTEM", recordedActor("SYSTEM"));
    }
}
