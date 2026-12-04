package com.example.tikitihub.service;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import com.example.tikitihub.exception.ForbiddenException;
import com.example.tikitihub.model.Ticket;

/**
 * Ownership rule for organizer actions: an event can be managed by its own organizer or by an admin.
 * SecurityConfig only checks role; every organizer write/read of an event must also pass through here.
 */
@Service
public class EventAccessService {

    public boolean canManage(Ticket event, UserDetails caller) {
        if (caller == null || event == null) {
            return false;
        }
        boolean isAdmin = caller.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        if (isAdmin) {
            return true;
        }
        return event.getOrganizer() != null
                && caller.getUsername().equalsIgnoreCase(event.getOrganizer().getEmail());
    }

    public void requireCanManage(Ticket event, UserDetails caller) {
        if (!canManage(event, caller)) {
            throw new ForbiddenException("You can only manage your own events");
        }
    }
}
