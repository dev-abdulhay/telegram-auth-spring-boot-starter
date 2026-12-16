package com.example.boot4smoke;

import io.github.dev_abdulhay.telegramauth.bot.TelegramBotLifecycle;
import io.github.dev_abdulhay.telegramauth.config.TelegramAuthAutoConfiguration;
import io.github.dev_abdulhay.telegramauth.pin.PinService;
import io.github.dev_abdulhay.telegramauth.pin.TelegramPinAutoConfiguration;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class SmokeAppTest {

    @Autowired ApplicationContext context;

    @Test
    void runsOnSpringBoot4AndJava25() {
        assertThat(SpringBootVersion.getVersion()).startsWith("4.");
        assertThat(Runtime.version().feature()).isGreaterThanOrEqualTo(25);
    }

    @Test
    void starterAutoConfigurationsLoadNextToJpa() {
        assertThat(context.getBeansOfType(TelegramAuthAutoConfiguration.class)).hasSize(1);
        assertThat(context.getBeansOfType(TelegramPinAutoConfiguration.class)).hasSize(1);
        assertThat(context.getBean(TokenGenerator.class)).isNotNull();
        assertThat(context.getBean(TelegramBotLifecycle.class)).isNotNull();
        assertThat(context.getBean(PinService.class)).isNotNull();
        assertThat(context.getBean("pinGateFilter")).isInstanceOf(FilterRegistrationBean.class);
        assertThat(context.getBean(EntityManagerFactory.class)).isNotNull();
        assertThat(context.getBean(NoteRepository.class).count()).isZero();
    }

    /** Auto-configurations are registered in their sorted order, so the bean order shows afterName worked. */
    @Test
    void starterIsOrderedAfterTheBoot4JpaAutoConfigurations() {
        List<String> names = Arrays.asList(context.getBeanDefinitionNames());
        int starter = names.indexOf(TelegramAuthAutoConfiguration.class.getName());
        int hibernate = names.indexOf("org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration");
        int repositories = names.indexOf("org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration");
        assertThat(hibernate).isNotNegative().isLessThan(starter);
        assertThat(repositories).isNotNegative().isLessThan(starter);
    }
}
