package com.enjoyrent.search;

import com.enjoyrent.common.business.BusinessStore;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JointCandidatesTest {
    private final BusinessStore db=mock(BusinessStore.class);
    private final PlatformTransactionManager tx=mock(PlatformTransactionManager.class);
    private final AssistantCandidates source=mock(AssistantCandidates.class);

    static JwtAuthenticationToken actor(String role){
        Jwt jwt=Jwt.withTokenValue("unit-test").header("typ","JWT").subject("1001").build();
        return new JwtAuthenticationToken(jwt,List.of(new SimpleGrantedAuthority("ROLE_"+role)));
    }

    private SemanticController controller(boolean enabled){
        when(db.postgres()).thenReturn(true);
        return new SemanticController(db,tx,"exercise","shadow","exact",2,5000,80,0,source,enabled);
    }

    private SemanticController.Ask request(String text,String sort,List<Long> ids){
        return new SemanticController.Ask(8,VectorFormat.MODEL,VectorFormat.TEMPLATE,
                Collections.nCopies(VectorFormat.DIM,0.25f),"杭州","西湖区","WHOLE",1L,320000L,
                null,List.of(7L),ids,60,new SemanticController.Keyword(text,sort));
    }

    @Test void requiresAuthenticatedTenantBeforeAnyRead(){
        var controller=controller(true);
        var req=request("整租 安静","rentAsc",List.of());
        assertEquals(401,assertThrows(ResponseStatusException.class,()->controller.candidates(req,null))
                .getStatusCode().value());
        assertEquals(403,assertThrows(ResponseStatusException.class,
                ()->controller.candidates(req,actor("OWNER"))).getStatusCode().value());
        assertThrows(ResponseStatusException.class,()->controller.search(req));
        verifyNoInteractions(source,tx);
    }

    @Test void switchAndLabelValidationAreCheckedBeforeRead(){
        var controller=controller(true);
        var disabled=controller(false);
        var auth=actor("TENANT");
        var req=request("整租","relevance",List.of());
        assertEquals(409,assertThrows(ResponseStatusException.class,()->disabled.candidates(req,auth))
                .getStatusCode().value());
        for(String text:Arrays.asList(null,"","安静  安静","安静 安静","私人住址","整租\n","安静 "," 整租","x".repeat(90))){
            assertEquals(400,assertThrows(ResponseStatusException.class,
                    ()->controller.candidates(request(text,"relevance",List.of()),auth)).getStatusCode().value());
        }
        for(String sort:Arrays.asList(null,"","latest","arbitrary")){
            assertThrows(ResponseStatusException.class,
                    ()->controller.candidates(request("整租",sort,List.of()),auth));
        }
        assertThrows(ResponseStatusException.class,()->controller.candidates(request("整租","rentAsc",List.of(5L)),auth));
        assertThrows(ResponseStatusException.class,()->controller.candidates(request("整租","rentAsc",null),auth));
        verifyNoInteractions(source,tx);
    }

    @Test void usesOneSetOfFiltersAndNoTransactionDuringES(){
        var controller=controller(true);
        var auth=actor("TENANT");
        var req=request("整租 安静","rentAsc",List.of());
        var es=new SearchController.Ask("整租 安静",null,"杭州","西湖区","WHOLE",1L,320000L,"rentAsc",200);
        when(source.currentCandidates(es,auth)).thenThrow(ElasticIndex.unavailable());
        assertThrows(ResponseStatusException.class,()->controller.candidates(req,auth));
        verify(source).currentCandidates(es,auth);
        verifyNoInteractions(tx);
    }

    @Test void oldJsonShapePreserved(){
        var json=new ObjectMapper();
        var node=json.valueToTree(request("整租","relevance",List.of()));
        ((tools.jackson.databind.node.ObjectNode)node).remove("keyword");
        assertNull(json.treeToValue(node,SemanticController.Ask.class).keyword());
        var result=new SemanticController.Candidates(3,List.of(),Map.of());
        assertFalse(json.valueToTree(result).has("keywords"));
        assertFalse(request("安静","rentAsc",List.of()).toString().contains("安静"));
    }
}
