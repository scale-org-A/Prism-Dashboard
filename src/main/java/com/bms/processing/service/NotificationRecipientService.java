package com.bms.processing.service;

import org.springframework.security.access.prepost.PreAuthorize;
import com.bms.processing.entity.NotificationRecipientEntity;
import com.bms.processing.repository.NotificationRecipientRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class NotificationRecipientService {

    private final NotificationRecipientRepository repository;

    public NotificationRecipientService(NotificationRecipientRepository repository) {
        this.repository = repository;
    }

    @PreAuthorize("@access.canManageRouting(authentication)")
    public List<NotificationRecipientEntity> findAll() {
        return repository.findAll();
    }

    @PreAuthorize("@access.canManageRouting(authentication)")
    public NotificationRecipientEntity save(NotificationRecipientEntity recipient) {
        return repository.save(recipient);
    }

    @PreAuthorize("@access.canManageRouting(authentication)")
    public void delete(NotificationRecipientEntity recipient) {
        repository.delete(recipient);
    }
}