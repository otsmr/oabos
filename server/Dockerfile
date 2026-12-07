FROM php:apache

ARG TZ=Europe/Berlin

RUN apt-get update \
    && apt-get install -y --no-install-recommends cron tzdata libonig-dev \
    && rm -rf /var/lib/apt/lists/* \
    && ln -sf /usr/share/zoneinfo/$TZ /etc/localtime \
    && echo $TZ > /etc/timezone

RUN docker-php-ext-install pdo pdo_mysql mbstring

# Enable mod_rewrite for images with apache
RUN if command -v a2enmod >/dev/null 2>&1; then \
        a2enmod rewrite headers \
    ;fi

# Feed refresh twice a day, see crontab
COPY crontab /etc/cron.d/refresh-feeds
RUN chmod 0644 /etc/cron.d/refresh-feeds

# cron forks into the background, Apache stays PID 1 so the job's output ends up in docker logs
CMD ["sh", "-c", "cron && exec apache2-foreground"]
