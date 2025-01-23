export interface StreamFilmsWithReviewResult {
  title: Title
  reviewScore: ReviewScore
  review: ReviewText
}
export interface FindFilmsWithReviewResult {
  title: Title
  reviewScore: ReviewScore
  review: ReviewText
}
export type ReviewScore = number;
export type ReviewText = string;
export type Title = string;