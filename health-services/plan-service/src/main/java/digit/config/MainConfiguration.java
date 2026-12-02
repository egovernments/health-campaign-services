package digit.config;
import tools.jackson.databind.json.JsonMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import java.util.TimeZone;
import tools.jackson.databind.ObjectMapper;
import org.egov.common.tracer.Boot4TracerConfiguration;
import org.springframework.jdbc.core.SingleColumnRowMapper;


@Import({Boot4TracerConfiguration.class})
public class MainConfiguration {

    @Value("${app.timezone}")
    private String timeZone;

    @PostConstruct
    public void initialize() {
        TimeZone.setDefault(TimeZone.getTimeZone(timeZone));
    }

    @Bean
    public JsonMapper objectMapper(){
        return JsonMapper.builder()
                .configureForJackson2()
                .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(tools.jackson.databind.SerializationFeature.FAIL_ON_EMPTY_BEANS)
                .defaultTimeZone(TimeZone.getTimeZone(timeZone))
                .build();
    }

    @Bean
    @Autowired
    public JacksonJsonHttpMessageConverter jacksonConverter(JsonMapper objectMapper) {
        return new JacksonJsonHttpMessageConverter(objectMapper);
    }

    @Bean
    public SingleColumnRowMapper singleColumnRowMapper() {
        return new SingleColumnRowMapper<>(String.class);
    }

}