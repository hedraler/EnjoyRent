package com.enjoyrent.search;

import java.util.List;
import org.springframework.security.core.Authentication;

/** Same authorization, ES scan and live inventory checks for individual and combined reads. */
interface AssistantCandidates {
    List<SearchController.Candidate> currentCandidates(SearchController.Ask ask, Authentication auth);
}
