package com.weiver.auth.service;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class KakaoUnlinkInboxScheduler {

    private final KakaoUnlinkInboxService inbox;

    @Scheduled(fixedDelay = 1000)
    public void processPendingReceipt() {
        inbox.processNext();
    }
}
