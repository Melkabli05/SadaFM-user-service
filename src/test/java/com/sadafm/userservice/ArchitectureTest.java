package com.sadafm.userservice;

import com.sadafm.userservice.preferences.service.NotificationPreferences;
import com.sadafm.userservice.preferences.service.PresencePreferences;
import com.sadafm.userservice.profile.dto.UserSummaryResponse;
import com.sadafm.userservice.profile.event.UserDeletedEvent;
import com.sadafm.userservice.profile.service.ProfileDirectory;
import com.sadafm.userservice.social.dto.SocialStatsResponse;
import com.sadafm.userservice.social.event.FollowRemovedEvent;
import com.sadafm.userservice.social.event.NewFollowerEvent;
import com.sadafm.userservice.social.service.SocialGraphService;
import com.sadafm.userservice.social.service.SocialRelationships;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.core.importer.Location;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.GeneralCodingRules;
import io.micronaut.http.annotation.Controller;
import io.micronaut.security.annotation.Secured;
import jakarta.inject.Inject;

import java.util.Arrays;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

@AnalyzeClasses(packages = "com.sadafm.userservice", importOptions = {ImportOption.DoNotIncludeTests.class, ArchitectureTest.OurCodeOnly.class})
class ArchitectureTest {

    /** Micronaut generates classes ({@code $X$Definition}, {@code X$Intercepted}, ...) beside ours at compile time; the rules are about what we wrote. */
    static final class OurCodeOnly implements ImportOption {
        @Override
        public boolean includes(Location location) {
            return !location.contains("$");
        }
    }

    private static final String ROOT = "com.sadafm.userservice.";

    private static ArchRule onlyContractsCross(String feature, Class<?>... contracts) {
        String owner = ROOT + feature;
        var allowed = Arrays.stream(contracts).map(type -> equivalentTo(type))
                .reduce((first, second) -> first.or(second)).orElseThrow();
        return noClasses().that().resideOutsideOfPackage(owner + "..")
                .should().dependOnClassesThat(resideInAPackage(owner + "..")
                        .and(not(allowed)));
    }

    @ArchTest
    static final ArchRule profile_boundary = onlyContractsCross("profile",
            ProfileDirectory.class, UserSummaryResponse.class, UserDeletedEvent.class);
    @ArchTest
    static final ArchRule social_boundary = onlyContractsCross("social",
            SocialRelationships.class, SocialGraphService.class, SocialStatsResponse.class, NewFollowerEvent.class, FollowRemovedEvent.class);
    @ArchTest
    static final ArchRule notification_boundary = noClasses().that().resideOutsideOfPackage(ROOT + "notification..")
            .should().dependOnClassesThat().resideInAPackage(ROOT + "notification..");

    @ArchTest
    static final ArchRule preferences_boundary = onlyContractsCross("preferences", NotificationPreferences.class,
            NotificationPreferences.Kind.class, PresencePreferences.class);

    @ArchTest
    static final ArchRule feature_layout = classes().that().doNotHaveSimpleName("Application")
            .should().resideInAnyPackage(ROOT + "profile.*..", ROOT + "social.*..",
                    ROOT + "notification.*..", ROOT + "preferences.*..", ROOT + "shared.*..");

    @ArchTest
    static final ArchRule shared_has_no_feature_dependencies = noClasses().that().resideInAPackage(ROOT + "shared..")
            .should().dependOnClassesThat().resideInAnyPackage(ROOT + "profile..", ROOT + "social..", ROOT + "notification..", ROOT + "preferences..");

    @ArchTest
    static final ArchRule repository_implementations_are_hidden = classes().that().resideInAPackage("..repository")
            .and().areTopLevelClasses().and().haveSimpleNameNotEndingWith("Store").should().bePackagePrivate();

    @ArchTest
    static final ArchRule controllers_are_hidden_and_secured = classes().that().areAnnotatedWith(Controller.class)
            .should().resideInAPackage("..web").andShould().bePackagePrivate().andShould().beAnnotatedWith(Secured.class);

    @ArchTest
    static final ArchRule transport_records_live_in_dto = classes().that().haveSimpleNameEndingWith("Request")
            .or().haveSimpleNameEndingWith("Response").should().resideInAPackage("..dto").andShould().beRecords();

    @ArchTest
    static final ArchRule service_contracts_live_in_service = classes().that().areInterfaces()
            .and().haveSimpleNameEndingWith("Service").should().resideInAPackage("..service");

    @ArchTest
    static final ArchRule web_does_not_access_storage = noClasses().that().resideInAPackage("..web")
            .should().dependOnClassesThat().resideInAPackage("..repository");

    @ArchTest
    static final ArchRule implementations_are_hidden = classes().that().haveSimpleNameEndingWith("Impl")
            .should().resideInAPackage("..service.impl").andShould().bePackagePrivate();

    @ArchTest
    static final ArchRule implementation_packages_are_private = classes().that().resideInAPackage("..service.impl")
            .and().areTopLevelClasses().should().bePackagePrivate();

    // ---- hygiene -------------------------------------------------------------------------------------

    @ArchTest
    static final ArchRule constructor_injection_only = noFields().should().beAnnotatedWith(Inject.class);

    @ArchTest
    static final ArchRule no_standard_streams = GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;

    @ArchTest
    static final ArchRule no_java_util_logging = GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING;
}
