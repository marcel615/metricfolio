-- 독립 리뷰를 평가한 수집본에 연결한다. 재수집 후에는 이전 수집본의 리뷰를 현재 리뷰로 표시하지 않는다.
alter table ai_review add column collection_id bigint references collection (id);
