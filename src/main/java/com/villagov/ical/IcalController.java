package com.villagov.ical;

import com.villagov.ical.IcalDtos.CreateIcalFeedRequest;
import com.villagov.ical.IcalDtos.IcalFeedResponse;
import com.villagov.ical.IcalDtos.IcalSyncResultResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class IcalController {

    private final IcalSyncService icalSyncService;

    public IcalController(IcalSyncService icalSyncService) {
        this.icalSyncService = icalSyncService;
    }

    @GetMapping(value = "/public/properties/{icalToken}/calendar.ics", produces = "text/calendar;charset=UTF-8")
    public ResponseEntity<String> exportIcs(@PathVariable String icalToken) {
        String ics = icalSyncService.exportPropertyIcs(icalToken);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "text/calendar; charset=utf-8")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"villagov-calendar.ics\"")
                .body(ics);
    }

    @GetMapping("/properties/{id}/ical-feeds")
    public List<IcalFeedResponse> listFeeds(@PathVariable UUID id) {
        return icalSyncService.listFeeds(id);
    }

    @PostMapping("/properties/{id}/ical-feeds")
    public ResponseEntity<IcalFeedResponse> addFeed(
            @PathVariable UUID id, @Valid @RequestBody CreateIcalFeedRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(icalSyncService.addFeed(id, request));
    }

    @PostMapping("/properties/{id}/ical-feeds/{feedId}/sync")
    public IcalSyncResultResponse syncFeed(@PathVariable UUID id, @PathVariable UUID feedId) {
        return icalSyncService.syncFeed(id, feedId);
    }

    @DeleteMapping("/properties/{id}/ical-feeds/{feedId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteFeed(@PathVariable UUID id, @PathVariable UUID feedId) {
        icalSyncService.deleteFeed(id, feedId);
    }
}
