package com.guest.auth;

import com.guest.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/** Default deny: a controller method with no access annotation is refused for everyone. */
@Component
public class AccessInterceptor implements HandlerInterceptor {
    private final SessionService sessions;

    public AccessInterceptor(SessionService sessions) {
        this.sessions = sessions;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) return true;
        if (method.hasMethodAnnotation(PublicEndpoint.class)) return true;

        CurrentUser user = sessions.require(request.getHeader(HttpHeaders.AUTHORIZATION));
        Requires requires = method.getMethodAnnotation(Requires.class);
        boolean allowed = requires != null
                ? user.role().permissions().contains(requires.value())
                : method.hasMethodAnnotation(SignedIn.class);
        if (!allowed) throw ApiException.forbidden();

        request.setAttribute(CurrentUser.ATTRIBUTE, user);
        return true;
    }
}
