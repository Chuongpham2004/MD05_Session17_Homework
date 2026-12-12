package org.example.md05_session17_homework.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HelloController {

    private static final Logger log = LoggerFactory.getLogger(HelloController.class);
    private static final Logger loadLog = LoggerFactory.getLogger("storex.load");

    @GetMapping("/hello")
    public String hello() {
        log.info("Xin chao tu StoreX");
        log.error("Loi gia lap de test Logstash");
        return "ok";
    }

    /**
     * Giả lập đợt Sale: ghi n dòng log liên tục và đo thời gian luồng request bị chiếm.
     * Với AsyncAppender, thời gian này gần như không đổi dù Logstash chậm hay dừng hẳn.
     */
    @GetMapping("/load")
    public String load(@RequestParam(defaultValue = "10000") int n) {
        long start = System.nanoTime();
        for (int i = 0; i < n; i++) {
            loadLog.info("Don hang Sale #{}", i);
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        return "Ghi " + n + " log trong " + ms + " ms";
    }
}
