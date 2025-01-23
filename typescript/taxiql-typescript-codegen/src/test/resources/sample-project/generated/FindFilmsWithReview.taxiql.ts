import TypedQuery from '@orbitalhq/taxiql-client';
import FindFilmsWithReviewResult from './types'

export const FindFilmsWithReview = {
   taxiQl: `query FindFilmsWithReview {
   find { Film[] } as {
      title : Title
      reviewScore : ReviewScore
      review : ReviewText
   }[]
}`
} as TypedQuery<FindFilmsWithReviewResult>;