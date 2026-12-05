package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.*;
import com.enjoyrent.identity.config.*;
import com.enjoyrent.promotion.service.CreatorDiscoveryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers=CreatorDiscoveryController.class)
@Import({SecurityConfig.class,SecurityResponseWriter.class})
class CreatorDiscoveryWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean CreatorDiscoveryService service;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean JwtUserConverter converter;

    @Test void allDiscoveryEndpointsRequireCreator() throws Exception {
        for (String path : List.of("/properties", "/properties/71", "/regions")) {
            mvc.perform(get("/api/creator/discovery"+path)).andExpect(status().isUnauthorized());
            for (String role : List.of("TENANT","OWNER","ADMIN"))
                mvc.perform(get("/api/creator/discovery"+path).with(jwt().jwt(t->t.subject("42"))
                    .authorities(new SimpleGrantedAuthority("ROLE_"+role)))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test void filtersAreBoundAndClientCannotChooseAnotherCreator() throws Exception {
        when(service.find(any(),eq("杭州"),eq("西湖区"),eq("ROOM"),eq(150000L),eq(400000L),eq("梧桐"),eq(true),eq("rent"),eq(2),eq(6)))
            .thenReturn(new PageResult<>(List.of(),2,6,0));
        var auth=jwt().jwt(t->t.subject("42")).authorities(new SimpleGrantedAuthority("ROLE_CREATOR"),new SimpleGrantedAuthority("ROLE_ADMIN"));
        mvc.perform(get("/api/creator/discovery/properties?city=杭州&district=西湖区&mode=ROOM&minRentFen=150000&maxRentFen=400000&keyword=梧桐&includePast=true&sort=rent&page=2&userId=999").with(auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        verify(service).find(argThat(a->a.userId()==42),eq("杭州"),eq("西湖区"),eq("ROOM"),eq(150000L),eq(400000L),eq("梧桐"),eq(true),eq("rent"),eq(2),eq(6));
        mvc.perform(get("/api/creator/discovery/properties/71?includePast=true&creatorUserId=999").with(auth)).andExpect(status().isOk());
        verify(service).detail(argThat(a->a.userId()==42),eq(71L),eq(true));
        mvc.perform(get("/api/creator/discovery/regions").with(auth)).andExpect(status().isOk());
        verify(service).regions(argThat(a->a.userId()==42),eq(false));
    }

    @Test void malformedNumericFilterIsRejectedBeforeService() throws Exception {
        mvc.perform(get("/api/creator/discovery/properties?minRentFen=abc")
            .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_CREATOR")))).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
