package cn.edu.cumt.campus.search.acceptance;

import cn.edu.cumt.campus.search.domain.model.AsrAudio;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.SortOption;
import cn.edu.cumt.campus.search.domain.model.agent.AgentParseContext;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;
import cn.edu.cumt.campus.search.domain.port.AsrPort;
import cn.edu.cumt.campus.search.domain.port.CandidateSortPort;
import cn.edu.cumt.campus.search.domain.port.IntentParserPort;
import cn.edu.cumt.campus.search.infrastructure.agent.DeterministicIntentParser;
import cn.edu.cumt.campus.search.infrastructure.asr.HttpAsrAdapter;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.sort.DefaultCandidateSortPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * NFR-C-012 / TASK-71303002：LLM/意图解析、ASR 与透明排序三类适配器均可仅通过
 * provider 配置完成替换，核心 Controller/Application 不依赖具体实现。
 */
class ProviderReplacementRegressionTest {

    private final ApplicationContextRunner parserRunner = new ApplicationContextRunner()
            .withUserConfiguration(ParserScanConfig.class);

    private final ApplicationContextRunner asrRunner = new ApplicationContextRunner()
            .withUserConfiguration(AsrScanConfig.class);

    private final ApplicationContextRunner sortRunner = new ApplicationContextRunner()
            .withUserConfiguration(SortScanConfig.class);

    @Test
    void defaultProvidersSelectBuiltInImplementations() {
        parserRunner.run(context -> {
            assertThat(context).hasSingleBean(IntentParserPort.class);
            assertThat(context.getBean(IntentParserPort.class)).isInstanceOf(DeterministicIntentParser.class);
            assertThat(context.getBean(SearchProperties.class).getAgent().getProvider())
                    .isEqualTo("deterministic");
        });

        asrRunner.run(context -> {
            assertThat(context).hasSingleBean(AsrPort.class);
            assertThat(context.getBean(AsrPort.class)).isInstanceOf(HttpAsrAdapter.class);
            assertThat(context.getBean(SearchProperties.class).getAsr().getProvider())
                    .isEqualTo("http");
        });

        sortRunner.run(context -> {
            assertThat(context).hasSingleBean(CandidateSortPort.class);
            assertThat(context.getBean(CandidateSortPort.class)).isInstanceOf(DefaultCandidateSortPort.class);
            assertThat(context.getBean(SearchProperties.class).getSort().getProvider())
                    .isEqualTo("default");
        });
    }

    @Test
    void providerConfigurationSwitchesParserAsrAndSortImplementations() {
        parserRunner
                .withUserConfiguration(CustomParserConfig.class)
                .withPropertyValues("campus.search.agent.provider=custom")
                .run(context -> {
                    assertThat(context).hasSingleBean(IntentParserPort.class);
                    assertThat(context).doesNotHaveBean(DeterministicIntentParser.class);
                    assertThat(context.getBean(IntentParserPort.class)).isInstanceOf(StubIntentParser.class);
                    assertThat(context.getBean(SearchProperties.class).getAgent().getProvider())
                            .isEqualTo("custom");
                });

        asrRunner
                .withUserConfiguration(CustomAsrConfig.class)
                .withPropertyValues("campus.search.asr.provider=custom")
                .run(context -> {
                    assertThat(context).hasSingleBean(AsrPort.class);
                    assertThat(context).doesNotHaveBean(HttpAsrAdapter.class);
                    assertThat(context.getBean(AsrPort.class)).isInstanceOf(StubAsrPort.class);
                    assertThat(context.getBean(SearchProperties.class).getAsr().getProvider())
                            .isEqualTo("custom");
                });

        sortRunner
                .withUserConfiguration(CustomSortConfig.class)
                .withPropertyValues("campus.search.sort.provider=custom")
                .run(context -> {
                    assertThat(context).hasSingleBean(CandidateSortPort.class);
                    assertThat(context).doesNotHaveBean(DefaultCandidateSortPort.class);
                    assertThat(context.getBean(CandidateSortPort.class)).isInstanceOf(StubSortPort.class);
                    assertThat(context.getBean(SearchProperties.class).getSort().getProvider())
                            .isEqualTo("custom");
                });
    }

    @Configuration
    @EnableConfigurationProperties(SearchProperties.class)
    @ComponentScan(basePackageClasses = DeterministicIntentParser.class)
    static class ParserScanConfig {
    }

    @Configuration
    @EnableConfigurationProperties(SearchProperties.class)
    @ComponentScan(basePackageClasses = HttpAsrAdapter.class)
    static class AsrScanConfig {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    @Configuration
    @EnableConfigurationProperties(SearchProperties.class)
    @ComponentScan(basePackageClasses = DefaultCandidateSortPort.class)
    static class SortScanConfig {
    }

    @Configuration
    static class CustomParserConfig {
        @Bean
        IntentParserPort customIntentParser() {
            return new StubIntentParser();
        }
    }

    @Configuration
    static class CustomAsrConfig {
        @Bean
        AsrPort customAsrPort() {
            return new StubAsrPort();
        }
    }

    @Configuration
    static class CustomSortConfig {
        @Bean
        CandidateSortPort customCandidateSortPort() {
            return new StubSortPort();
        }
    }

    static class StubIntentParser implements IntentParserPort {
        @Override
        public ParsedIntent parse(String message, AgentParseContext context) {
            return ParsedIntent.empty();
        }
    }

    static class StubAsrPort implements AsrPort {
        @Override
        public AsrTranscript transcribe(AsrAudio audio, String traceId) {
            return new AsrTranscript("替换后的语音转写", 0.95, audio.durationMs());
        }
    }

    static class StubSortPort implements CandidateSortPort {
        @Override
        public Comparator<RoomCandidate> comparator(SortOption option) {
            return Comparator.comparing(RoomCandidate::roomId);
        }

        @Override
        public List<RoomCandidate> sort(List<RoomCandidate> candidates, SortOption option) {
            candidates.sort(comparator(option));
            return candidates;
        }

        @Override
        public List<RoomCandidate> annotate(List<RoomCandidate> sorted, SortOption option) {
            return new ArrayList<>(sorted);
        }

        @Override
        public String ruleText(SortOption option) {
            return option.ruleText();
        }
    }
}