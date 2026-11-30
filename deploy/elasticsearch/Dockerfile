# Elasticsearch + IK 中文分词
# 官方镜像不带 analysis-ik，这里在构建时装上；插件缺失时后端会退回默认分词。
ARG ES_VERSION=8.15.0
FROM docker.elastic.co/elasticsearch/elasticsearch:${ES_VERSION}

# FROM 之前的 ARG 在构建阶段不可见，需要重新声明
ARG ES_VERSION
ARG IK_URL=https://get.infini.cloud/elasticsearch/analysis-ik/${ES_VERSION}

RUN bin/elasticsearch-plugin install --batch ${IK_URL}
