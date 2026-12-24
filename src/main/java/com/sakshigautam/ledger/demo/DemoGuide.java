package com.sakshigautam.ledger.demo;

import java.util.Map;
import java.util.stream.Collectors;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Tells visitors of the live demo what they can try: the front page reads "x-demo", Swagger UI shows the text. */
@Configuration(proxyBeanMethods = false)
@Profile("demo")
class DemoGuide {

    @Bean
    OpenApiCustomizer demoInstructions(@Value("${DEMO_API_KEY}") String demoKey) {
        String accounts = DemoData.SAMPLES.stream()
                .map(sample -> "| " + sample.name() + " | `" + sample.id() + "` |").collect(Collectors.joining("\n"));
        String guide = """


                ### Try it
                The money is pretend, and everyone shares these accounts, so don't enter real personal details.

                1. Click **Authorize**, paste the demo key `%s` and click **Authorize** again.
                2. Open **POST /api/v1/transfers**, click **Try it out**, and enter any new text as `Idempotency-Key`.
                3. Use this as the request body and click **Execute**: \
                `{"fromAccountId": "%s", "toAccountId": "%s", "amountPaise": 5000}`
                4. Look at the balance with **GET /api/v1/accounts/{id}**, or send step 3 again with the same key: \
                the money moves only once.

                | Account | ID |
                |---|---|
                %s
                """.formatted(demoKey, DemoData.SAMPLES.get(0).id(), DemoData.SAMPLES.get(1).id(), accounts);
        return api -> {
            api.getInfo().setDescription(api.getInfo().getDescription() + guide);
            api.getInfo().addExtension("x-demo", Map.of("key", demoKey, "accounts", DemoData.SAMPLES.stream()
                    .map(sample -> Map.of("id", sample.id().toString(), "name", sample.name())).toList()));
        };
    }
}
