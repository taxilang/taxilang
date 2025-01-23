import TypedStream from '@orbitalhq/taxiql-client';
import StreamFilmsWithReviewResult from './types'

export const StreamFilmsWithReview = {
   taxiQl: `query StreamFilmsWithReview {
   stream { Film } as {
      title : Title
      reviewScore : ReviewScore
      review : ReviewText
   }[]
}`
} as TypedStream<StreamFilmsWithReviewResult>;