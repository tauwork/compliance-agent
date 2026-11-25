package com.pcmvp.llm.usage;

import com.pcmvp.llm.usage.dto.UsageDetailRow;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * 用量看板接口。
 *
 * GET /api/stats/llm-usage?from=yyyy-MM-dd&to=yyyy-MM-dd&userId=可选
 * GET /api/stats/llm-usage/details?from=...&to=...&userId=可选&limit=可选
 *
 * from / to 必填，闭区间，按 created_at 日期过滤；userId 不传 = 全部用户。
 */
@RestController
@RequestMapping("/api/stats")
public class LlmUsageController {

    private final LlmUsageService service;

    public LlmUsageController(LlmUsageService service) {
        this.service = service;
    }

    @GetMapping("/llm-usage")
    public Map<String, Object> usage(@RequestParam String from,
                                     @RequestParam String to,
                                     @RequestParam(required = false) Long userId) {
        LocalDate fromDate = parse(from, "from");
        LocalDate toDate = parse(to, "to");
        if (fromDate.isAfter(toDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from 不能晚于 to");
        }
        return service.usage(fromDate, toDate, userId);
    }

    @GetMapping("/llm-usage/details")
    public List<UsageDetailRow> details(@RequestParam String from,
                                        @RequestParam String to,
                                        @RequestParam(required = false) Long userId,
                                        @RequestParam(defaultValue = "500") int limit) {
        LocalDate fromDate = parse(from, "from");
        LocalDate toDate = parse(to, "to");
        if (fromDate.isAfter(toDate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from 不能晚于 to");
        }
        return service.details(fromDate, toDate, userId, limit);
    }

    private LocalDate parse(String value, String name) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, name + " 日期格式应为 yyyy-MM-dd");
        }
    }
}
