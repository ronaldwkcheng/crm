package com.ronald.crm.common.web;

import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** A batch update item without its {@code request} is reported as a validation error on that item. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class BatchUpdateMissingRequestTest {

    @Autowired
    private MockMvc mockMvc;

    @ParameterizedTest
    @CsvSource(quoteCharacter = '`', value = {
            "/api/metadata/schemas/batch/update, {\"internalName\":\"customer\"}",
            "/api/metadata/schemas/customer/properties/batch/update, {\"internalName\":\"email\"}",
            "/api/metadata/associations/batch/update, {\"internalName\":\"any\"}",
            "/api/metadata/enum-types/batch/update, {\"internalName\":\"any\"}",
            "/api/metadata/enum-types/any/values/batch/update, {\"itemValue\":\"any\"}",
            "/api/data/customer/instances/batch/update, {\"id\":1}"
    })
    void missingRequestIsAValidationError(String url, String item) throws Exception {
        mockMvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("[" + item + "]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errorCount", is(1)))
                .andExpect(jsonPath("$.results[0].error", startsWith("request: ")));
    }
}
