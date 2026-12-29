package com.smartledger.controller;

import com.smartledger.common.exception.BizException;
import com.smartledger.common.exception.GlobalExceptionHandler;
import com.smartledger.common.util.UserContext;
import com.smartledger.service.BillService;
import com.smartledger.service.StatService;
import com.smartledger.service.impl.BillServiceImpl;
import com.smartledger.service.impl.StatServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RequestContractTest {

    private MockMvc mvc;
    private final BillService bills = mock(BillService.class);

    @BeforeEach
    void setUp() {
        UserContext.setOpenid("u");
        mvc = MockMvcBuilders.standaloneSetup(new BillController(null, bills),
                        new StatController(mock(StatService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {"month", "daily", "category", "trend"})
    void keepsStatRoutes(String path) throws Exception {
        mvc.perform(get("/api/bill/stat/" + path)).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void invalidParametersAndBodiesReturn400() throws Exception {
        for (var request : java.util.List.of(
                get("/api/bill/detail"), get("/api/bill/detail?billId=wrong"),
                get("/api/bill/list?size=wrong"), multipart("/api/bill/parse-image"),
                post("/api/bill/parse").contentType(MediaType.APPLICATION_JSON).content("{"))) {
            mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        }
    }

    @Test
    void serviceRejectsInvalidRangesBeforeQuery() throws Exception {
        MockMvc real = MockMvcBuilders.standaloneSetup(
                        new BillController(null, new BillServiceImpl(null, null, null, null, null, null, null, null)),
                        new StatController(new StatServiceImpl(null, null)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        for (String path : new String[]{"list?dateStart=2026-03-01&dateEnd=2026-02-28",
                "stat/month?month=2026-13", "stat/daily?dateEnd=2026-02-31"}) {
            real.perform(get("/api/bill/" + path)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        }
    }

    @Test
    void businessErrorsKeepHttp200() throws Exception {
        for (int code = 1001; code <= 1008; code++) {
            when(bills.detail("u", (long) code)).thenThrow(new BizException(code, "业务失败", null));
            mvc.perform(get("/api/bill/detail?billId=" + code)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(code));
        }
    }
}
