package com.enjoyrent.booking.service;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.*;
import org.springframework.stereotype.Component;

@Component @RequiredArgsConstructor
public class DemoPolicy {
    private final Environment environment;
    public boolean enabled(){return environment.acceptsProfiles(Profiles.of("demo & !prod"));}
}
